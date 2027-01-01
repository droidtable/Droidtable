// SPDX-License-Identifier: GPL-3.0-or-later
#include "droidtable_host.h"
#include <limits.h>
#include "xmp_semantics.h"

#include "common/colorspaces.h"
/* the camera matrix tables colorin.c compiles in (it includes this file too): its enhanced, vendor and alternate
 * color matrix entries exist only for the cameras listed here */
#include "common/colormatrices.c"
#include "common/color_picker.h"
#include "common/darktable.h"
#include "common/database.h"
#include "common/exif.h"
#include "common/film.h"
#include "common/image.h"
#include "common/image_cache.h"
#include "common/iop_order.h"
#include "common/iop_profile.h"
#include "common/rgb_norms.h"
#include "common/math.h"
#include "common/mipmap_cache.h"
#include "common/metadata.h"
#include "common/utility.h"
#include "common/variables.h"
#include "control/conf.h"
#include "develop/blend.h"
#include "develop/develop.h"
#include "develop/imageop.h"
#include "develop/masks.h"
#include "develop/pixelpipe_hb.h"
#include "imageio/imageio_common.h"
#include "imageio/imageio_module.h"
#include "libs/colorpicker.h"
#include "libs/lib.h"

#include <glib/gstdio.h>
#include <libxml/parser.h>
#include <libxml/xpath.h>
#include <libxml/xpathInternals.h>
#include <errno.h>
#include <float.h>
#include <math.h>
#include <stdarg.h>
#include <stdlib.h>
#include <zlib.h>

#define DT_NS BAD_CAST "http://darktable.sf.net/"
#define RDF_NS BAD_CAST "http://www.w3.org/1999/02/22-rdf-syntax-ns#"

G_LOCK_DEFINE_STATIC(engine);
static enum { FRESH, READY, FINISHED } lifecycle;
static dt_imgid_t active_id = NO_IMGID;
static dd_image_handle active_handle, next_handle = 1;
static char **initialization_arguments;
static char *resource_directory;
static char *active_raw_path, *active_sidecar_path;
static gboolean active_sidecar_generated;
static dt_develop_t active_develop;
static gboolean active_develop_ready;
static xmlDoc *expected_sidecar;
static char *opened_sidecar_bytes, *candidate_directory;
static gsize opened_sidecar_size;

/* Persistent preview state of the open image (dd_host_render_preview): a develop loaded like an export and an
 * export-type pipe whose nodes and cache survive between renders, so unchanged upstream modules are cache hits. */
#define PREVIEW_CACHE_ENTRIES 64
#define PREVIEW_CACHE_MEMORY_FRACTION 8
static struct
{
  dt_develop_t dev;
  dt_dev_pixelpipe_t pipe;
  dt_mipmap_buffer_t input;
  gboolean ready;
} preview;

/* The zoomed view (dd_host_render_region, protocol 19), desktop's full pipe next to its preview pipe: a second
 * export-type pipe on the same develop and input buffer as [preview], with its own cache lines, that renders only a
 * rectangle of the image at the zoom scale. It lives and dies with [preview]. */
#define DETAIL_CACHE_ENTRIES 32
#define DETAIL_CACHE_MEMORY_FRACTION 16
static struct
{
  dt_dev_pixelpipe_t pipe;
  gboolean ready;
} detail;

/* Drops the cache lines of both interactive pipes from [order] on (the GUI's refresh after a change the piece hash
 * does not see). */
static void invalidate_preview_pipes(int32_t order, const char *tag)
{
  dt_dev_pixelpipe_cache_invalidate_later(&preview.pipe, order, tag);
  if(detail.ready) dt_dev_pixelpipe_cache_invalidate_later(&detail.pipe, order, tag);
}

static dd_status create_preview(int levels, dd_error *error);
static dd_status ensure_preview(dd_error *error);
static dd_status process_preview(uint32_t max_dimension, uint16_t **pixels, int *out_width, int *out_height,
                                 dt_iop_module_t *mask_module, uint32_t maskdisplay, dd_error *error);
/* Set by dd_host_render_filmic_mask around its render: the mask module (filmicrgb) shows its highlight
 * reconstruction mask computed from its input instead of a blend mask. Engine lock held. */
static gboolean filmic_mask_mode = FALSE;
/* Byte offsets in filmicrgb.c's dt_iop_filmicrgb_data_t (darktable 5.6.2: max_grad, white_source, grey_source,
 * black_source, reconstruct_threshold, reconstruct_feather, three reconstruct_* floats, normalize). */
#define DD_FILMIC_DATA_FEATHER_OFFSET (5 * 4)
#define DD_FILMIC_DATA_NORMALIZE_OFFSET (9 * 4)
static dd_status expect_mask_rows(const uint8_t *forms_tlv, uint32_t forms_size, int num, dd_error *error);

/* The module "in focus" (dd_host_set_focus, protocol 18): desktop's dev->gui_module for the preview pipe. Its
 * operation_tags_filter() skips the later modules with those tags (dt_iop_module_is_skipped), e.g. retouch hides
 * crop, framing and the other cropping/decoration modules so the whole image can be retouched. Engine lock held. */
static struct
{
  gboolean set;
  char operation[64];
  int32_t priority;
} focus;

static dt_iop_module_t *focus_module(void)
{
  if(!focus.set || !preview.ready) return NULL;
  for(GList *entry = preview.dev.iop; entry; entry = entry->next)
  {
    dt_iop_module_t *candidate = entry->data;
    if(!strcmp(candidate->op, focus.operation) && candidate->multi_priority == focus.priority) return candidate;
  }
  return NULL;
}

/* After dt_dev_pixelpipe_synch_all (which re-enables pieces from the history): disables the pieces darktable skips
 * while [focus] has the GUI focus, exactly dt_iop_module_is_skipped (imageop.c) — its operation_tags_filter() meets
 * the piece's operation_tags() and the piece comes later in the pipe. Disabled pieces drop out of processing,
 * dimensions and distort transforms, as skipped ones do on desktop's screen pipes. */
static void apply_focus_skip(dt_dev_pixelpipe_t *pipe)
{
  const dt_iop_module_t *module = focus_module();
  const int filter = module ? module->operation_tags_filter() : 0;
  if(!filter) return;
  for(GList *node = pipe->nodes; node; node = node->next)
  {
    dt_dev_pixelpipe_iop_t *piece = node->data;
    if(piece->module != module && (filter & piece->module->operation_tags())
       && module->iop_order < piece->module->iop_order)
      piece->enabled = FALSE;
  }
}

static xmlNode *expected_description(void)
{
  xmlNode *root = xmlDocGetRootElement(expected_sidecar);
  if(!root) return NULL;
  for(xmlNode *rdf = root->children; rdf; rdf = rdf->next)
    for(xmlNode *node = rdf->children; node; node = node->next)
      if(node->type == XML_ELEMENT_NODE && xmlHasNsProp(node, BAD_CAST "xmp_version", DT_NS))
        return node;
  return NULL;
}

#ifndef _WIN32
#include <signal.h>

/* dt_init installs darktable's crash handler and re-installs the "preserved" handlers through
 * signal(), which drops sigaction flags (SA_SIGINFO, SA_ONSTACK). Embedded in a managed runtime such
 * as Android's ART, which handles SIGSEGV itself for null checks and stack overflow, that breaks the
 * host process. The host takes over crash containment (separate process), so the exact signal
 * dispositions from before dt_init are restored afterwards. */
static const int preserved_signals[] = { SIGHUP, SIGINT, SIGQUIT, SIGILL, SIGABRT, SIGBUS, SIGFPE,
                                         SIGSEGV, SIGPIPE, SIGALRM, SIGTERM, SIGCHLD, SIGXCPU, SIGXFSZ };
#define PRESERVED_SIGNALS (sizeof(preserved_signals) / sizeof(preserved_signals[0]))
typedef struct { struct sigaction actions[PRESERVED_SIGNALS]; } signal_state;

static void save_signal_state(signal_state *state)
{
  for(size_t i = 0; i < PRESERVED_SIGNALS; ++i) sigaction(preserved_signals[i], NULL, &state->actions[i]);
}

static void restore_signal_state(const signal_state *state)
{
  for(size_t i = 0; i < PRESERVED_SIGNALS; ++i) sigaction(preserved_signals[i], &state->actions[i], NULL);
}
#else
typedef struct { int unused; } signal_state;
static void save_signal_state(signal_state *state) { (void)state; }
static void restore_signal_state(const signal_state *state) { (void)state; }
#endif

static dd_stage default_stage(dd_status code)
{
  switch(code)
  {
    case DD_INITIALIZATION_FAILED: return DD_STAGE_INITIALIZE;
    case DD_MISSING_RESOURCE: return DD_STAGE_RESOURCE;
    case DD_INVALID_SIDECAR:
    case DD_UNSUPPORTED_MODULE_VERSION:
    case DD_UNSUPPORTED_BLEND_VERSION:
    case DD_UNSUPPORTED_HISTORY:
    case DD_UNSUPPORTED_EDIT: return DD_STAGE_SIDECAR;
    case DD_MISSING_MODULE: return DD_STAGE_RESOURCE;
    case DD_IMPORT_FAILED: return DD_STAGE_IMPORT;
    case DD_DECODE_FAILED: return DD_STAGE_DECODE;
    case DD_MEMORY_FAILED:
    case DD_EXPORT_FAILED: return DD_STAGE_RENDER;
    case DD_OUTPUT_FAILED: return DD_STAGE_OUTPUT;
    default: return DD_STAGE_NONE;
  }
}

static dd_status result_at(dd_error *error, dd_status code, dd_stage stage,
                           int native_code, const char *format, ...)
{
  if(error)
  {
    error->code = code;
    error->stage = stage;
    error->native_code = native_code;
    va_list args;
    va_start(args, format);
    g_vsnprintf(error->message, sizeof(error->message), format, args);
    va_end(args);
  }
  return code;
}

static dd_status result(dd_error *error, dd_status code, const char *format, ...)
{
  if(error)
  {
    error->code = code;
    error->stage = default_stage(code);
    error->native_code = 0;
    va_list args;
    va_start(args, format);
    g_vsnprintf(error->message, sizeof(error->message), format, args);
    va_end(args);
  }
  return code;
}

static gboolean absolute_path(const char *path)
{
  return path && *path && g_utf8_validate(path, -1, NULL) && g_path_is_absolute(path);
}

static gboolean resource_exists(const char *directory, const char *relative, gboolean is_dir)
{
  char *path = g_build_filename(directory, relative, NULL);
  gboolean exists = g_file_test(path, is_dir ? G_FILE_TEST_IS_DIR : G_FILE_TEST_IS_REGULAR)
                    && g_access(path, is_dir ? R_OK | X_OK : R_OK) == 0;
  g_free(path);
  return exists;
}

static gboolean required_resources_exist(const dd_host_options *options, dd_error *error)
{
  static const char *const resource_files[] = {
    "darktablerc", "wb_presets.json", "noiseprofiles.json", "rawspeed/cameras.xml"
  };
  for(size_t i = 0; i < G_N_ELEMENTS(resource_files); ++i)
  {
    if(!resource_exists(options->resource_directory, resource_files[i], FALSE))
    {
      char *path = g_build_filename(options->resource_directory, resource_files[i], NULL);
      result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                "Required darktable resource is missing: %s", path);
      g_free(path);
      return FALSE;
    }
  }
  static const char *const module_directories[] = {
    "plugins", "plugins/imageio/format"
  };
  for(size_t i = 0; i < G_N_ELEMENTS(module_directories); ++i)
  {
    if(!resource_exists(options->module_directory, module_directories[i], TRUE))
    {
      char *path = g_build_filename(options->module_directory, module_directories[i], NULL);
      result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                "Required darktable module directory is missing: %s", path);
      g_free(path);
      return FALSE;
    }
  }
  return TRUE;
}

static xmlChar *property(xmlNode *node, const char *name)
{
  return xmlGetNsProp(node, BAD_CAST name, DT_NS);
}

static gboolean integer_property(xmlNode *node, const char *name, int *value)
{
  xmlChar *text = property(node, name);
  if(!text) return FALSE;
  char *end = NULL;
  gint64 number = g_ascii_strtoll((char *)text, &end, 10);
  gboolean valid = *text && end && !*end && number >= 0 && number <= INT_MAX;
  if(valid) *value = (int)number;
  xmlFree(text);
  return valid;
}

/* Bound decompression to the native struct size before handing XMP to Exiv2. */
static gboolean decode_parameters(const xmlChar *text, void *output, size_t size)
{
  if(!text || !size) return FALSE;
  size_t length = strlen((const char *)text);
  if(length >= 4 && !strncmp((const char *)text, "gz", 2))
  {
    if(!g_ascii_isdigit(text[2]) || !g_ascii_isdigit(text[3])
       || (text[2] == '0' && text[3] == '0')) return FALSE;
    gsize compressed_size = 0;
    guchar *compressed = g_base64_decode((const char *)text + 4, &compressed_size);
    uLongf decoded_size = size;
    int status = uncompress(output, &decoded_size, compressed, compressed_size);
    g_free(compressed);
    return status == Z_OK && decoded_size == size;
  }
  if(length != size * 2) return FALSE;
  for(size_t i = 0; i < size; ++i)
  {
    int high = g_ascii_xdigit_value(text[2 * i]);
    int low = g_ascii_xdigit_value(text[2 * i + 1]);
    if(high < 0 || low < 0) return FALSE;
    ((unsigned char *)output)[i] = (high << 4) | low;
  }
  return TRUE;
}

/* TRUE when "op,instance" occurs in a serialized iop order list "op,inst,op,inst,...". */
static gboolean order_list_contains(const char *list, const char *operation, int instance)
{
  if(!list) return instance == 0;
  gchar **parts = g_strsplit(list, ",", -1);
  gboolean found = FALSE;
  const guint count = g_strv_length(parts);
  for(guint i = 0; !found && i + 1 < count; i += 2)
    found = !strcmp(parts[i], operation) && atoi(parts[i + 1]) == instance;
  g_strfreev(parts);
  return found;
}

/* Compare the imported masks_history rows with the sidecar's masks, entry by entry. */
static dd_status validate_masks(xmlXPathObject *masks, dt_imgid_t imported, dd_error *error)
{
  const int count = masks && masks->nodesetval ? masks->nodesetval->nodeNr : 0;
  if(!dt_is_valid_imgid(imported))
  {
    for(int i = 0; i < count; ++i)
    {
      int value;
      xmlNode *item = masks->nodesetval->nodeTab[i];
      if(!integer_property(item, "mask_num", &value) || !integer_property(item, "mask_id", &value)
         || !integer_property(item, "mask_type", &value) || !integer_property(item, "mask_version", &value)
         || !integer_property(item, "mask_nb", &value))
        return result(error, DD_INVALID_SIDECAR, "Mask %d: missing or invalid attributes", i);
    }
    return DD_OK;
  }
  sqlite3_stmt *rows = NULL;
  dd_status status = DD_OK;
  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
                        "SELECT num, formid, form, name, version, points, points_count, source"
                        " FROM main.masks_history WHERE imgid=?1 ORDER BY rowid",
                        -1, &rows, NULL) != SQLITE_OK
     || sqlite3_bind_int(rows, 1, imported) != SQLITE_OK)
  {
    sqlite3_finalize(rows);
    return result(error, DD_IMPORT_FAILED, "Cannot verify imported masks");
  }
  for(int i = 0; i < count && status == DD_OK; ++i)
  {
    xmlNode *item = masks->nodesetval->nodeTab[i];
    int num, id, type, version, points;
    xmlChar *name = property(item, "mask_name");
    xmlChar *encoded_points = property(item, "mask_points");
    xmlChar *encoded_source = property(item, "mask_src");
    if(!integer_property(item, "mask_num", &num) || !integer_property(item, "mask_id", &id)
       || !integer_property(item, "mask_type", &type) || !integer_property(item, "mask_version", &version)
       || !integer_property(item, "mask_nb", &points) || !name || !encoded_points || !encoded_source)
      status = result(error, DD_INVALID_SIDECAR, "Mask %d: missing or invalid attributes", i);
    else if(sqlite3_step(rows) != SQLITE_ROW)
      status = result(error, DD_IMPORT_FAILED, "Mask %d: missing from native import", i);
    else
    {
      const int points_size = sqlite3_column_bytes(rows, 5);
      const int source_size = sqlite3_column_bytes(rows, 7);
      void *decoded_points = g_malloc0(MAX(points_size, 1));
      void *decoded_source = g_malloc0(MAX(source_size, 1));
      const unsigned char *native_name = sqlite3_column_text(rows, 3);
      if(sqlite3_column_int(rows, 0) != num || sqlite3_column_int(rows, 1) != id
         || sqlite3_column_int(rows, 2) != type || sqlite3_column_int(rows, 4) != version
         || sqlite3_column_int(rows, 6) != points
         || !native_name || strcmp((const char *)native_name, (const char *)name)
         || !decode_parameters(encoded_points, decoded_points, points_size)
         || memcmp(sqlite3_column_blob(rows, 5), decoded_points, points_size)
         || !decode_parameters(encoded_source, decoded_source, source_size)
         || memcmp(sqlite3_column_blob(rows, 7), decoded_source, source_size))
        status = result(error, DD_IMPORT_FAILED, "Mask %d (%s): native import differs from validated XMP",
                        i, (const char *)name);
      g_free(decoded_points);
      g_free(decoded_source);
    }
    xmlFree(name);
    xmlFree(encoded_points);
    xmlFree(encoded_source);
  }
  if(status == DD_OK && sqlite3_step(rows) != SQLITE_DONE)
    status = result(error, DD_IMPORT_FAILED, "Unexpected additional imported mask rows");
  sqlite3_finalize(rows);
  return status;
}

/* The imported module order must be the sidecar's: same list when darktable stores one. */
static dd_status validate_order(const char *list, dt_imgid_t imported, dd_error *error)
{
  if(!dt_is_valid_imgid(imported)) return DD_OK;
  sqlite3_stmt *row = NULL;
  dd_status status = DD_OK;
  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
                        "SELECT iop_list FROM main.module_order WHERE imgid=?1", -1, &row, NULL) != SQLITE_OK
     || sqlite3_bind_int(row, 1, imported) != SQLITE_OK || sqlite3_step(row) != SQLITE_ROW)
    status = result(error, DD_IMPORT_FAILED, "Cannot verify imported module order");
  else
  {
    const unsigned char *native = sqlite3_column_text(row, 0);
    if(native && (!list || strcmp((const char *)native, list)))
      status = result(error, DD_IMPORT_FAILED, "Imported module order differs from validated XMP");
  }
  sqlite3_finalize(row);
  return status;
}

static dd_status validate_history(const char *sidecar, dt_imgid_t imported, dd_error *error)
{
  GStatBuf file_info;
  if(g_stat(sidecar, &file_info) || file_info.st_size <= 0 || file_info.st_size > 4 * 1024 * 1024)
    return result(error, DD_INVALID_SIDECAR, "Sidecar must be a readable XML file under 4 MiB");
  xmlDoc *document = xmlReadFile(sidecar, NULL, XML_PARSE_NONET);
  if(!document) return result(error, DD_INVALID_SIDECAR, "Cannot parse sidecar XML");
  xmlXPathContext *context = xmlXPathNewContext(document);
  xmlXPathObject *descriptions = NULL, *items = NULL, *masks = NULL;
  xmlChar *order_list = NULL;
  sqlite3_stmt *rows = NULL;
  dd_status status = DD_INVALID_SIDECAR;
  if(document->intSubset || document->extSubset || !context)
  {
    result(error, status, "DTD sidecars are not supported");
    goto done;
  }
  xmlXPathRegisterNs(context, BAD_CAST "rdf", RDF_NS);
  xmlXPathRegisterNs(context, BAD_CAST "dt", DT_NS);
  descriptions = xmlXPathEvalExpression(BAD_CAST "//rdf:Description[@dt:xmp_version]", context);
  items = xmlXPathEvalExpression(BAD_CAST "//dt:history/rdf:Seq/rdf:li", context);
  masks = xmlXPathEvalExpression(BAD_CAST "//dt:masks_history/rdf:Seq/rdf:li", context);
  if(!descriptions || !descriptions->nodesetval || descriptions->nodesetval->nodeNr != 1
     || !items || !items->nodesetval || items->nodesetval->nodeNr < 1)
  {
    result(error, status, "Expected one darktable description and a nonempty history");
    goto done;
  }
  xmlNode *description = descriptions->nodesetval->nodeTab[0];
  int version, order, history_end;
  order_list = property(description, "iop_order_list");
  const char *list = order_list && *order_list ? (const char *)order_list : NULL;
  if(!integer_property(description, "xmp_version", &version) || version != 5
     || !integer_property(description, "iop_order_version", &order)
     || order >= DT_IOP_ORDER_LAST || (order == DT_IOP_ORDER_CUSTOM && !list)
     || !integer_property(description, "history_end", &history_end)
     || history_end > items->nodesetval->nodeNr)
  {
    status = result(error, DD_UNSUPPORTED_HISTORY,
                    "Host engine requires XMP v5 with a known module order (custom orders need their list)");
    goto done;
  }
  if(dt_is_valid_imgid(imported))
  {
    const char *sql = "SELECT h.num, h.module, h.operation, h.op_params, h.enabled,"
                      " h.blendop_params, h.blendop_version, h.multi_priority, i.history_end,"
                      " h.multi_name"
                      " FROM main.history h JOIN main.images i ON i.id=h.imgid"
                      " WHERE h.imgid=?1 ORDER BY h.num";
    if(sqlite3_prepare_v2(dt_database_get(darktable.db), sql, -1, &rows, NULL) != SQLITE_OK
       || sqlite3_bind_int(rows, 1, imported) != SQLITE_OK)
    {
      status = result(error, DD_IMPORT_FAILED, "Cannot verify imported native history");
      goto done;
    }
  }
  for(int i = 0; i < items->nodesetval->nodeNr; ++i)
  {
    xmlNode *item = items->nodesetval->nodeTab[i];
    xmlChar *operation = property(item, "operation");
    dt_iop_module_so_t *shared = NULL;
    for(GList *entry = darktable.iop; operation && entry; entry = entry->next)
    {
      dt_iop_module_so_t *candidate = entry->data;
      if(!strcmp(candidate->op, (const char *)operation)) { shared = candidate; break; }
    }
    if(!shared)
    {
      status = result(error, DD_MISSING_MODULE, "History %d: missing module %s",
                      i, operation ? (const char *)operation : "(missing operation)");
      xmlFree(operation);
      goto done;
    }
    int module_version, blend_version, priority, enabled, number;
    if(!integer_property(item, "modversion", &module_version) || module_version != shared->version())
      status = result(error, DD_UNSUPPORTED_MODULE_VERSION,
                      "History %d (%s): requires current module version %d; migrations deferred",
                      i, operation, shared->version());
    else if(!integer_property(item, "blendop_version", &blend_version)
            || blend_version != dt_develop_blend_version())
      status = result(error, DD_UNSUPPORTED_BLEND_VERSION, "History %d (%s): unsupported blend version", i, operation);
    else if(!integer_property(item, "multi_priority", &priority)
            || !order_list_contains(list, (const char *)operation, priority)
            || !integer_property(item, "enabled", &enabled) || enabled > 1
            || !integer_property(item, "num", &number) || number != i)
      status = result(error, DD_UNSUPPORTED_HISTORY, "History %d (%s): invalid sequence or unsupported instance", i, operation);
    else
    {
      dt_iop_module_t *module = g_malloc0(sizeof(*module));
      if(dt_iop_load_module_by_so(module, shared, NULL))
        status = result(error, DD_MISSING_MODULE, "Cannot initialize module %s", operation);
      else
      {
        xmlChar *parameters = property(item, "params");
        xmlChar *blending = property(item, "blendop_params");
        xmlChar *instance_name = property(item, "multi_name");
        void *decoded = g_malloc0(module->params_size);
        dt_develop_blend_params_t blend = { 0 };
        const unsigned char *native_name = rows ? NULL : BAD_CAST "";
        if(!decode_parameters(parameters, decoded, module->params_size)
           || !decode_parameters(blending, &blend, sizeof(blend)) || !instance_name)
          status = result(error, DD_INVALID_SIDECAR, "History %d (%s): invalid parameter blob", i, operation);
        else if(blend.mask_mode & ~(DEVELOP_MASK_ENABLED | DEVELOP_MASK_MASK
                                    | DEVELOP_MASK_CONDITIONAL | DEVELOP_MASK_RASTER))
          status = result(error, DD_INVALID_SIDECAR, "History %d (%s): unknown mask mode", i, operation);
        else if(rows && (sqlite3_step(rows) != SQLITE_ROW
                         || sqlite3_column_int(rows, 0) != number
                         || sqlite3_column_int(rows, 1) != module_version
                         || !sqlite3_column_text(rows, 2)
                         || strcmp((const char *)sqlite3_column_text(rows, 2), (const char *)operation)
                         || sqlite3_column_bytes(rows, 3) != module->params_size
                         || memcmp(sqlite3_column_blob(rows, 3), decoded, module->params_size)
                         || sqlite3_column_int(rows, 4) != enabled
                         || sqlite3_column_bytes(rows, 5) != sizeof(blend)
                         || memcmp(sqlite3_column_blob(rows, 5), &blend, sizeof(blend))
                         || sqlite3_column_int(rows, 6) != blend_version
                         || sqlite3_column_int(rows, 7) != priority
                         || sqlite3_column_int(rows, 8) != history_end
                         || !(native_name = sqlite3_column_text(rows, 9))
                         || strcmp((const char *)native_name, (const char *)instance_name)))
          status = result(error, DD_IMPORT_FAILED, "History %d (%s): native import differs from validated XMP", i, operation);
        else
          status = DD_OK;
        g_free(decoded);
        xmlFree(parameters);
        xmlFree(blending);
        xmlFree(instance_name);
        dt_iop_cleanup_module(module);
      }
      g_free(module);
    }
    xmlFree(operation);
    if(status != DD_OK) goto done;
  }
  if(rows && sqlite3_step(rows) != SQLITE_DONE)
    status = result(error, DD_IMPORT_FAILED, "Unexpected additional imported history rows");
  if(status == DD_OK) status = validate_masks(masks, imported, error);
  if(status == DD_OK) status = validate_order(list, imported, error);
done:
  xmlFree(order_list);
  sqlite3_finalize(rows);
  xmlXPathFreeObject(masks);
  xmlXPathFreeObject(items);
  xmlXPathFreeObject(descriptions);
  xmlXPathFreeContext(context);
  xmlFreeDoc(document);
  return status;
}

static gboolean supported_edit_operation(const char *operation)
{
  return operation && (!strcmp(operation, "exposure") || !strcmp(operation, "bilat") || !strcmp(operation, "sharpen")
                       || !strcmp(operation, "temperature") || !strcmp(operation, "channelmixerrgb")
                       || !strcmp(operation, "colorbalancergb") || !strcmp(operation, "flip")
                       || !strcmp(operation, "crop") || !strcmp(operation, "highlights")
                       || !strcmp(operation, "ashift") || !strcmp(operation, "lens")
                       || !strcmp(operation, "vignette") || !strcmp(operation, "toneequal")
                       || !strcmp(operation, "sigmoid") || !strcmp(operation, "primaries")
                       || !strcmp(operation, "colorequal") || !strcmp(operation, "nlmeans")
                       || !strcmp(operation, "hazeremoval") || !strcmp(operation, "hotpixels")
                       || !strcmp(operation, "cacorrect") || !strcmp(operation, "cacorrectrgb")
                       || !strcmp(operation, "grain") || !strcmp(operation, "censorize")
                       || !strcmp(operation, "blurs") || !strcmp(operation, "enlargecanvas")
                       || !strcmp(operation, "colorharmonizer") || !strcmp(operation, "borders")
                       || !strcmp(operation, "retouch") || !strcmp(operation, "denoiseprofile")
                       || !strcmp(operation, "rasterfile") || !strcmp(operation, "graduatednd")
                       || !strcmp(operation, "agx") || !strcmp(operation, "filmicrgb")
                       || !strcmp(operation, "atrous") || !strcmp(operation, "diffuse")
                       || !strcmp(operation, "rgbcurve") || !strcmp(operation, "rgblevels")
                       || !strcmp(operation, "bloom")
                       || !strcmp(operation, "rawprepare") || !strcmp(operation, "demosaic")
                       || !strcmp(operation, "colorin") || !strcmp(operation, "colorout"));
}

static dd_status fill_history_report(dd_history_report *report, dd_error *error)
{
  memset(report, 0, sizeof(*report));
  report->struct_size = sizeof(*report);
  if(active_develop_ready)
  {
    report->xmp_version = 5;
    report->history_count = (uint32_t)g_list_length(active_develop.history);
    report->history_end = (uint32_t)active_develop.history_end;
    /* Report the persisted XMP order, not the develop loader's internal list classification. */
    report->iop_order_version = (uint32_t)dt_ioppr_get_iop_order_version(active_id);
    sqlite3_stmt *rows = NULL;
    if(sqlite3_prepare_v2(dt_database_get(darktable.db),
                          "SELECT count(*) FROM main.masks_history WHERE imgid=?1",
                          -1, &rows, NULL) != SQLITE_OK
       || sqlite3_bind_int(rows, 1, active_id) != SQLITE_OK
       || sqlite3_step(rows) != SQLITE_ROW)
    {
      sqlite3_finalize(rows);
      return result(error, DD_IMPORT_FAILED, "Cannot count imported mask history");
    }
    report->mask_history_count = (uint32_t)sqlite3_column_int(rows, 0);
    sqlite3_finalize(rows);
  }
  else
  {
    xmlDoc *document = xmlReadFile(active_sidecar_path, NULL, XML_PARSE_NONET);
    if(!document) return result(error, DD_INVALID_SIDECAR, "Cannot parse imported sidecar for history report");
    xmlXPathContext *context = xmlXPathNewContext(document);
    xmlXPathObject *descriptions = NULL, *items = NULL, *masks = NULL;
    dd_status status = DD_INVALID_SIDECAR;
    if(document->intSubset || document->extSubset || !context)
    {
      result(error, status, "DTD sidecars are not supported");
      goto report_done;
    }
    xmlXPathRegisterNs(context, BAD_CAST "rdf", RDF_NS);
    xmlXPathRegisterNs(context, BAD_CAST "dt", DT_NS);
    descriptions = xmlXPathEvalExpression(BAD_CAST "//rdf:Description[@dt:xmp_version]", context);
    items = xmlXPathEvalExpression(BAD_CAST "//dt:history/rdf:Seq/rdf:li", context);
    masks = xmlXPathEvalExpression(BAD_CAST "//dt:masks_history/rdf:Seq/rdf:li", context);
    if(!descriptions || !descriptions->nodesetval || descriptions->nodesetval->nodeNr != 1
       || !items || !items->nodesetval || !masks || !masks->nodesetval)
    {
      result(error, status, "Cannot read history report from imported sidecar");
      goto report_done;
    }

    int version, history_end, order_version;
    xmlNode *description = descriptions->nodesetval->nodeTab[0];
    if(!integer_property(description, "xmp_version", &version)
       || !integer_property(description, "history_end", &history_end)
       || !integer_property(description, "iop_order_version", &order_version)
       || history_end > items->nodesetval->nodeNr)
    {
      result(error, status, "Imported sidecar has invalid history report fields");
      goto report_done;
    }
    report->xmp_version = (uint32_t)version;
    report->history_count = (uint32_t)items->nodesetval->nodeNr;
    report->history_end = (uint32_t)history_end;
    report->mask_history_count = (uint32_t)masks->nodesetval->nodeNr;
    report->iop_order_version = (uint32_t)order_version;
    status = DD_OK;

report_done:
    xmlXPathFreeObject(masks);
    xmlXPathFreeObject(items);
    xmlXPathFreeObject(descriptions);
    xmlXPathFreeContext(context);
    xmlFreeDoc(document);
    if(status != DD_OK) return status;
  }
  for(GList *entry = darktable.iop; entry; entry = entry->next)
  {
    const dt_iop_module_so_t *module = entry->data;
    if(!strcmp(module->op, "exposure"))
      report->editable_modules |= DD_EDIT_CAPABILITY_EXPOSURE;
    else if(!strcmp(module->op, "bilat"))
      report->editable_modules |= DD_EDIT_CAPABILITY_LOCAL_CONTRAST;
    else if(!strcmp(module->op, "sharpen"))
      report->editable_modules |= DD_EDIT_CAPABILITY_SHARPEN;
    else if(!strcmp(module->op, "temperature"))
      report->editable_modules |= DD_EDIT_CAPABILITY_WHITE_BALANCE;
    else if(!strcmp(module->op, "channelmixerrgb"))
      report->editable_modules |= DD_EDIT_CAPABILITY_COLOR_CALIBRATION;
    else if(!strcmp(module->op, "colorbalancergb"))
      report->editable_modules |= DD_EDIT_CAPABILITY_COLOR_BALANCE_RGB;
    else if(!strcmp(module->op, "flip"))
      report->editable_modules |= DD_EDIT_CAPABILITY_ORIENTATION;
    else if(!strcmp(module->op, "crop"))
      report->editable_modules |= DD_EDIT_CAPABILITY_CROP;
    else if(!strcmp(module->op, "highlights"))
      report->editable_modules |= DD_EDIT_CAPABILITY_HIGHLIGHTS;
    else if(!strcmp(module->op, "ashift"))
      report->editable_modules |= DD_EDIT_CAPABILITY_ASHIFT;
    else if(!strcmp(module->op, "lens"))
      report->editable_modules |= DD_EDIT_CAPABILITY_LENS;
    else if(!strcmp(module->op, "vignette"))
      report->editable_modules |= DD_EDIT_CAPABILITY_VIGNETTE;
    else if(!strcmp(module->op, "toneequal"))
      report->editable_modules |= DD_EDIT_CAPABILITY_TONEEQUAL;
    else if(!strcmp(module->op, "sigmoid"))
      report->editable_modules |= DD_EDIT_CAPABILITY_SIGMOID;
    else if(!strcmp(module->op, "primaries"))
      report->editable_modules |= DD_EDIT_CAPABILITY_PRIMARIES;
    else if(!strcmp(module->op, "nlmeans"))
      report->editable_modules |= DD_EDIT_CAPABILITY_NLMEANS;
    else if(!strcmp(module->op, "hazeremoval"))
      report->editable_modules |= DD_EDIT_CAPABILITY_HAZEREMOVAL;
    else if(!strcmp(module->op, "hotpixels"))
      report->editable_modules |= DD_EDIT_CAPABILITY_HOTPIXELS;
    else if(!strcmp(module->op, "cacorrect"))
      report->editable_modules |= DD_EDIT_CAPABILITY_CACORRECT;
    else if(!strcmp(module->op, "cacorrectrgb"))
      report->editable_modules |= DD_EDIT_CAPABILITY_CACORRECT_RGB;
    else if(!strcmp(module->op, "grain"))
      report->editable_modules |= DD_EDIT_CAPABILITY_GRAIN;
    else if(!strcmp(module->op, "censorize"))
      report->editable_modules |= DD_EDIT_CAPABILITY_CENSORIZE;
    else if(!strcmp(module->op, "blurs"))
      report->editable_modules |= DD_EDIT_CAPABILITY_BLURS;
    else if(!strcmp(module->op, "enlargecanvas"))
      report->editable_modules |= DD_EDIT_CAPABILITY_ENLARGE_CANVAS;
    else if(!strcmp(module->op, "colorharmonizer"))
      report->editable_modules |= DD_EDIT_CAPABILITY_COLOR_HARMONIZER;
    else if(!strcmp(module->op, "colorequal"))
      report->editable_modules |= DD_EDIT_CAPABILITY_COLOREQUAL;
    else if(!strcmp(module->op, "borders"))
      report->editable_modules |= DD_EDIT_CAPABILITY_BORDERS;
    else if(!strcmp(module->op, "retouch"))
      report->editable_modules |= DD_EDIT_CAPABILITY_RETOUCH;
    else if(!strcmp(module->op, "denoiseprofile"))
      report->editable_modules |= DD_EDIT_CAPABILITY_DENOISEPROFILE;
    else if(!strcmp(module->op, "rasterfile"))
      report->editable_modules |= DD_EDIT_CAPABILITY_RASTERFILE;
    else if(!strcmp(module->op, "graduatednd"))
      report->editable_modules |= DD_EDIT_CAPABILITY_GRADUATEDND;
    else if(!strcmp(module->op, "agx"))
      report->editable_modules |= DD_EDIT_CAPABILITY_AGX;
    else if(!strcmp(module->op, "filmicrgb"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_FILMICRGB;
    else if(!strcmp(module->op, "atrous"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_ATROUS;
    else if(!strcmp(module->op, "diffuse"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_DIFFUSE;
    else if(!strcmp(module->op, "rawprepare"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_RAWPREPARE;
    else if(!strcmp(module->op, "demosaic"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_DEMOSAIC;
    else if(!strcmp(module->op, "colorin"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_COLORIN;
    else if(!strcmp(module->op, "colorout"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_COLOROUT;
    else if(!strcmp(module->op, "rgbcurve"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_RGBCURVE;
    else if(!strcmp(module->op, "rgblevels"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_RGBLEVELS;
    else if(!strcmp(module->op, "bloom"))
      report->editable_modules_ext |= DD_EDIT_CAPABILITY_EXT_BLOOM;
  }
  report->editable_modules |= DD_EDIT_CAPABILITY_MASKS;
  return result(error, DD_OK, "Reported validated darktable history");
}

static dd_status initialize_edit_develop(const dd_history_report *imported, dd_error *error)
{
  if(active_develop_ready) return DD_OK;
  dt_dev_init(&active_develop, FALSE);
  active_develop.image_storage.id = active_id;
  active_develop.iop = dt_iop_load_modules(&active_develop);
  if(!active_develop.iop)
  {
    dt_dev_cleanup(&active_develop);
    return result(error, DD_IMPORT_FAILED, "Cannot initialize native editing modules");
  }
  active_develop_ready = TRUE;
  dt_dev_read_history_ext(&active_develop, active_id, TRUE);
  dt_dev_pop_history_items_ext(&active_develop, active_develop.history_end);
  if(imported->history_count != (uint32_t)g_list_length(active_develop.history)
     || imported->history_end != (uint32_t)active_develop.history_end)
  {
    dt_dev_cleanup(&active_develop);
    active_develop_ready = FALSE;
    return result(error, DD_IMPORT_FAILED, "Native history state differs from the validated sidecar");
  }
  return DD_OK;
}

static void set_dt_property(xmlNode *node, xmlNs *dt, const char *name, const char *value)
{
  xmlSetNsProp(node, dt, BAD_CAST name, BAD_CAST value);
}

/* The history row the native engine just wrote for the first edit of a module that was not in the history yet. */
static dd_status expect_new_instance(xmlNode *sequence, xmlNode *description, int count, dd_error *error)
{
  xmlNode *template_item = NULL;
  for(xmlNode *node = sequence->children; node; node = node->next)
    if(node->type == XML_ELEMENT_NODE) template_item = node;
  if(!template_item) return result(error, DD_UNSUPPORTED_EDIT, "Cannot add a module to an empty history");
  sqlite3_stmt *row = NULL;
  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
      "SELECT module, operation, op_params, enabled, blendop_params, blendop_version, multi_priority, multi_name,"
      " multi_name_hand_edited FROM main.history WHERE imgid=?1 AND num=?2", -1, &row, NULL) != SQLITE_OK
     || sqlite3_bind_int(row, 1, active_id) != SQLITE_OK || sqlite3_bind_int(row, 2, count) != SQLITE_OK
     || sqlite3_step(row) != SQLITE_ROW)
  {
    sqlite3_finalize(row);
    return result(error, DD_UNSUPPORTED_EDIT, "Cannot read the history item the native engine added");
  }
  xmlNode *next = xmlCopyNode(template_item, 1);
  xmlAddChild(sequence, next);
  xmlNs *dt = xmlSearchNsByHref(expected_sidecar, description, DT_NS);
  char *text = g_strdup_printf("%d", count);
  set_dt_property(next, dt, "num", text);
  g_free(text);
  set_dt_property(next, dt, "operation", (const char *)sqlite3_column_text(row, 1));
  text = g_strdup_printf("%d", sqlite3_column_int(row, 0));
  set_dt_property(next, dt, "modversion", text);
  g_free(text);
  set_dt_property(next, dt, "enabled", sqlite3_column_int(row, 3) ? "1" : "0");
  char *encoded = dt_exif_xmp_encode(sqlite3_column_blob(row, 2), sqlite3_column_bytes(row, 2), NULL);
  set_dt_property(next, dt, "params", encoded);
  free(encoded);
  encoded = dt_exif_xmp_encode(sqlite3_column_blob(row, 4), sqlite3_column_bytes(row, 4), NULL);
  set_dt_property(next, dt, "blendop_params", encoded);
  free(encoded);
  text = g_strdup_printf("%d", sqlite3_column_int(row, 5));
  set_dt_property(next, dt, "blendop_version", text);
  g_free(text);
  text = g_strdup_printf("%d", sqlite3_column_int(row, 6));
  set_dt_property(next, dt, "multi_priority", text);
  g_free(text);
  const char *name = (const char *)sqlite3_column_text(row, 7);
  set_dt_property(next, dt, "multi_name", name ? name : "");
  text = g_strdup_printf("%d", sqlite3_column_int(row, 8));
  set_dt_property(next, dt, "multi_name_hand_edited", text);
  g_free(text);
  sqlite3_finalize(row);
  return DD_OK;
}

/* Sets the expected blendop properties of the history item a mask edit changed (blend is the raw
 * 420-byte blob; NULL leaves the cloned item's blend state, like a plain parameter edit). */
static void expect_blend(xmlNode *item, xmlNs *dt, const uint8_t *blend)
{
  if(!blend) return;
  char *encoded = dt_exif_xmp_encode(blend, (int)sizeof(dt_develop_blend_params_t), NULL);
  xmlSetNsProp(item, dt, BAD_CAST "blendop_version", BAD_CAST "14");
  xmlSetNsProp(item, dt, BAD_CAST "blendop_params", BAD_CAST encoded);
  free(encoded);
}

static dd_status expect_module_edit(const dt_iop_module_t *module, gboolean new_instance, gboolean merged,
                                    gboolean enabled, const uint8_t *blend, const uint8_t *forms_tlv,
                                    uint32_t forms_size, dd_error *error)
{
  xmlNode *description = expected_description(), *sequence = NULL, *previous = NULL, *last_item = NULL;
  for(xmlNode *node = description->children; node; node = node->next)
    if(node->type == XML_ELEMENT_NODE && xmlStrEqual(node->name, BAD_CAST "history")
       && node->ns && xmlStrEqual(node->ns->href, DT_NS))
      for(xmlNode *child = node->children; child; child = child->next)
        if(child->type == XML_ELEMENT_NODE && xmlStrEqual(child->name, BAD_CAST "Seq"))
          sequence = child;
  if(!sequence) return result(error, DD_UNSUPPORTED_EDIT, "Missing expected history sequence");
  int count = 0;
  for(xmlNode *node = sequence->children; node; node = node->next)
  {
    if(node->type != XML_ELEMENT_NODE) continue;
    ++count;
    xmlChar *op = property(node, "operation");
    int priority;
    if(op && !strcmp((const char *)op, module->op)
       && integer_property(node, "multi_priority", &priority) && priority == module->multi_priority)
      previous = node;
    last_item = node;
    xmlFree(op);
  }
  xmlNs *dt = xmlSearchNsByHref(expected_sidecar, description, DT_NS);
  char *number;
  if(merged)
  {
    /* darktable folds an edit of the instance on top of the history into its last item when the params are
     * equal (switching a module on or off right after its last change): that item changes, none is appended. */
    if(!previous || previous != last_item) return result(error, DD_UNSUPPORTED_EDIT, "Missing expected module instance");
    xmlSetNsProp(previous, dt, BAD_CAST "enabled", BAD_CAST(enabled ? "1" : "0"));
    set_dt_property(previous, dt, "multi_name", module->multi_name);
    char *edited = g_strdup_printf("%d", module->multi_name_hand_edited ? 1 : 0);
    set_dt_property(previous, dt, "multi_name_hand_edited", edited);
    g_free(edited);
    expect_blend(previous, dt, blend);
    if(forms_tlv)
    {
      int num;
      if(!integer_property(previous, "num", &num)) return result(error, DD_UNSUPPORTED_EDIT, "Missing expected item num");
      dd_status rows = expect_mask_rows(forms_tlv, forms_size, num, error);
      if(rows != DD_OK) return rows;
    }
    --count;
  }
  else if(new_instance)
  {
    dd_status added = expect_new_instance(sequence, description, count, error);
    if(added != DD_OK) return added;
    /* A further instance makes the writer add Xmp.darktable.iop_order_list (custom order or multiple
     * instances, like exif.cc does): mirror the list the native order code just wrote into the DB. */
    int order_version = 0;
    if(integer_property(description, "iop_order_version", &order_version))
    {
      GList *order_list = dt_ioppr_get_iop_order_list(active_id, TRUE);
      if(order_version == DT_IOP_ORDER_CUSTOM || dt_ioppr_has_multiple_instances(order_list))
      {
        char *text = dt_ioppr_serialize_text_iop_order_list(order_list);
        set_dt_property(description, dt, "iop_order_list", text);
        g_free(text);
      }
      g_list_free_full(order_list, free);
    }
    /* a mask edit on a newly added instance: the appended item is the sequence's last child */
    xmlNode *appended_last = NULL;
    for(xmlNode *node = sequence->children; node; node = node->next)
      if(node->type == XML_ELEMENT_NODE) appended_last = node;
    if(appended_last)
    {
      expect_blend(appended_last, dt, blend);
      if(forms_tlv)
      {
        dd_status rows = expect_mask_rows(forms_tlv, forms_size, count, error);
        if(rows != DD_OK) return rows;
      }
    }
  }
  else
  {
    if(!previous) return result(error, DD_UNSUPPORTED_EDIT, "Missing expected module instance");
    xmlNode *next = xmlCopyNode(previous, 1);
    xmlAddChild(sequence, next);
    number = g_strdup_printf("%d", count);
    xmlSetNsProp(next, dt, BAD_CAST "num", BAD_CAST number);
    g_free(number);
    char *params = dt_exif_xmp_encode(module->params, module->params_size, NULL);
    xmlSetNsProp(next, dt, BAD_CAST "params", BAD_CAST params);
    free(params);
    xmlSetNsProp(next, dt, BAD_CAST "enabled", BAD_CAST(enabled ? "1" : "0"));
    set_dt_property(next, dt, "multi_name", module->multi_name);
    char *edited = g_strdup_printf("%d", module->multi_name_hand_edited ? 1 : 0);
    set_dt_property(next, dt, "multi_name_hand_edited", edited);
    g_free(edited);
    expect_blend(next, dt, blend);
    if(forms_tlv)
    {
      dd_status rows = expect_mask_rows(forms_tlv, forms_size, count, error);
      if(rows != DD_OK) return rows;
    }
  }
  number = g_strdup_printf("%d", count + 1);
  xmlSetNsProp(description, dt, BAD_CAST "history_end", BAD_CAST number);
  g_free(number);
  char *encoded;

  sqlite3_stmt *row = NULL;
  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
      "SELECT current_hash FROM main.history_hash WHERE imgid=?1", -1, &row, NULL) != SQLITE_OK
     || sqlite3_bind_int(row, 1, active_id) != SQLITE_OK || sqlite3_step(row) != SQLITE_ROW
     || sqlite3_column_bytes(row, 0) <= 0)
  {
    sqlite3_finalize(row);
    return result(error, DD_IMPORT_FAILED, "Cannot verify native edit history hash");
  }
  encoded = dt_exif_xmp_encode(sqlite3_column_blob(row, 0), sqlite3_column_bytes(row, 0), NULL);
  xmlSetNsProp(description, dt, BAD_CAST "history_current_hash", BAD_CAST encoded);
  free(encoded);
  sqlite3_finalize(row);
  return DD_OK;
}

static gboolean same_canonical_path(const char *first, const char *second)
{
  char *canonical_first = g_canonicalize_filename(first, NULL);
  char *canonical_second = g_canonicalize_filename(second, NULL);
  gboolean equal = g_strcmp0(canonical_first, canonical_second) == 0;
  g_free(canonical_first);
  g_free(canonical_second);
  return equal;
}

static dd_status restore_sidecar_provenance(dd_error *error)
{
  xmlNode *description = expected_description();
  if(!description) return result(error, DD_INVALID_SIDECAR, "Missing expected XMP description");
  const char *timestamps[] = { "import_timestamp", "change_timestamp", "export_timestamp", "print_timestamp" };
  sqlite3_stmt *row = NULL;
  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
      "UPDATE main.images SET import_timestamp=?1,change_timestamp=?2,export_timestamp=?3,"
      "print_timestamp=?4 WHERE id=?5", -1, &row, NULL) != SQLITE_OK)
    return result(error, DD_IMPORT_FAILED, "Cannot prepare sidecar timestamp preservation");
  gboolean valid = TRUE;
  for(int i = 0; valid && i < 4; ++i)
  {
    xmlChar *value = property(description, timestamps[i]);
    if(value)
    {
      char *end;
      errno = 0;
      gint64 number = g_ascii_strtoll((const char *)value, &end, 10);
      valid = *value && !*end && !errno && sqlite3_bind_int64(row, i + 1, number) == SQLITE_OK;
    }
    else valid = sqlite3_bind_null(row, i + 1) == SQLITE_OK;
    xmlFree(value);
  }
  valid = valid && sqlite3_bind_int(row, 5, active_id) == SQLITE_OK && sqlite3_step(row) == SQLITE_DONE;
  sqlite3_finalize(row);
  if(!valid) return result(error, DD_IMPORT_FAILED, "Cannot preserve sidecar timestamps");

  if(sqlite3_prepare_v2(dt_database_get(darktable.db),
      "INSERT INTO main.history_hash(imgid,basic_hash,auto_hash,current_hash) VALUES(?1,?2,?3,?4)"
      " ON CONFLICT(imgid) DO UPDATE SET basic_hash=excluded.basic_hash,auto_hash=excluded.auto_hash,"
      "current_hash=excluded.current_hash", -1, &row, NULL) != SQLITE_OK)
    return result(error, DD_IMPORT_FAILED, "Cannot prepare history hash preservation");
  valid = sqlite3_bind_int(row, 1, active_id) == SQLITE_OK;
  const char *hashes[] = { "history_basic_hash", "history_auto_hash", "history_current_hash" };
  for(int i = 0; valid && i < 3; ++i)
  {
    xmlChar *value = property(description, hashes[i]);
    GBytes *bytes = value ? dd_xmp_decode_blob(value) : NULL;
    if(value && !bytes) valid = FALSE;
    else if(bytes)
    {
      gsize size;
      const void *data = g_bytes_get_data(bytes, &size);
      valid = sqlite3_bind_blob(row, i + 2, data, (int)size, SQLITE_TRANSIENT) == SQLITE_OK;
    }
    else valid = sqlite3_bind_null(row, i + 2) == SQLITE_OK;
    if(bytes) g_bytes_unref(bytes);
    xmlFree(value);
  }
  valid = valid && sqlite3_step(row) == SQLITE_DONE;
  sqlite3_finalize(row);
  if(!valid) return result(error, DD_IMPORT_FAILED, "Cannot preserve sidecar history hashes");
  return DD_OK;
}

dd_status dd_host_initialize(const dd_host_options *options, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != FRESH)
    status = result(error, DD_INVALID_STATE, "Only one initialization per process is supported");
  else if(!options || !absolute_path(options->config_directory)
          || !absolute_path(options->cache_directory) || !absolute_path(options->temporary_directory)
          || !absolute_path(options->resource_directory) || !absolute_path(options->module_directory))
    status = result(error, DD_INVALID_ARGUMENT, "All engine directories must be absolute UTF-8 paths");
  else if(!required_resources_exist(options, error))
    status = DD_MISSING_RESOURCE;
  else
  {
    const char *private_dirs[] = { options->config_directory, options->cache_directory,
                                  options->temporary_directory };
    char *defaults = g_build_filename(options->resource_directory, "darktablerc", NULL);
    status = DD_OK;
    if(!g_file_test(defaults, G_FILE_TEST_IS_REGULAR)
       || !g_file_test(options->module_directory, G_FILE_TEST_IS_DIR))
      status = result(error, DD_IO_ERROR, "Missing darktable resources or module directory");
    for(int i = 0; status == DD_OK && i < 3; ++i)
      if(g_file_test(private_dirs[i], G_FILE_TEST_EXISTS))
        status = result(error, DD_IO_ERROR, "Private directory must not already exist: %s", private_dirs[i]);
    for(int i = 0; status == DD_OK && i < 3; ++i)
      if(g_mkdir(private_dirs[i], 0700))
        status = result(error, DD_IO_ERROR, "Cannot create private directory: %s", private_dirs[i]);
    if(status == DD_OK)
    {
      char *contents = NULL;
      gsize length = 0;
      char *config = g_build_filename(options->config_directory, "darktablerc", NULL);
      GError *io_error = NULL;
      if(!g_file_get_contents(defaults, &contents, &length, &io_error)
         || !g_file_set_contents(config, contents, length, &io_error))
        status = result(error, DD_IO_ERROR, "Cannot stage default configuration: %s",
                        io_error ? io_error->message : "unknown I/O error");
      g_clear_error(&io_error);
      g_free(config);
      g_free(contents);
    }
    g_free(defaults);
    if(status == DD_OK)
    {
      const char *arguments[] = {
        "droidtable-host", "--library", ":memory:", "--disable-opencl",
        "--configdir", options->config_directory, "--cachedir", options->cache_directory,
        "--tmpdir", options->temporary_directory, "--datadir", options->resource_directory,
        "--moduledir", options->module_directory,
        "--conf", "opencl=false", "--conf", "write_sidecar_files=never",
        "--conf", "ui_last/import_apply_metadata=false", NULL
      };
      int count = G_N_ELEMENTS(arguments) - 1;
      initialization_arguments = g_new0(char *, count + 1);
      for(int i = 0; i < count; ++i) initialization_arguments[i] = g_strdup(arguments[i]);
      g_free(resource_directory);
      resource_directory = g_strdup(options->resource_directory);
      /* dt_init mutates argv and retains its program-name pointer. */
      char **mutable_arguments = g_memdup2(initialization_arguments, (count + 1) * sizeof(char *));
      lifecycle = FINISHED;
      signal_state saved;
      save_signal_state(&saved);
      const int init_failed = dt_init(count, mutable_arguments, FALSE, FALSE, NULL);
      restore_signal_state(&saved);
      if(init_failed)
        status = result(error, DD_INITIALIZATION_FAILED, "Native initialization failed; restart the host process");
      else if(!dt_imageio_get_format_by_name("png"))
      {
        dt_cleanup();
        status = result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                           "Native initialization succeeded but the PNG format module is unavailable");
      }
      else
      {
        for(GList *entry = dt_metadata_get_list(); entry; entry = entry->next)
        {
          const dt_metadata_t *metadata = entry->data;
          if(metadata->internal) continue;
          char *key = g_strdup_printf("plugins/lighttable/metadata/%s_flag",
                                      dt_metadata_get_tag_subkey(metadata->tagname));
          dt_conf_set_int(key, DT_METADATA_FLAG_IMPORTED);
          g_free(key);
        }
        dt_conf_set_bool("darkroom/ui/auto_module_name_update", FALSE);
        /* Plain values, not --conf overrides: those win over dt_conf_set and would pin export's PNG settings. */
        dt_conf_set_int("plugins/imageio/format/png/bpp", 16);
        dt_conf_set_int("plugins/imageio/format/png/compression", 5);
        candidate_directory = g_strdup(options->temporary_directory);
        lifecycle = READY;
        status = result(error, DD_OK, "Initialized CPU-only darktable engine");
      }
      g_free(mutable_arguments);
    }
  }
  G_UNLOCK(engine);
  return status;
}

static const char *const workflows[] = {
  "scene-referred (sigmoid)", "scene-referred (filmic)", "scene-referred (AgX)", "display-referred (legacy)", "none"
};

/* darktable's preferences dialog changes the workflow and raises DT_SIGNAL_PREFERENCES_CHANGE, whose handler
 * (_iop_preferences_changed in develop/imageop.c) rebuilds the built-in presets of every module whose presets depend
 * on the preferences: it deletes the write-protected presets of the module and runs _init_presets. The engine never
 * iterates darktable's main loop, so the signal cannot be raised here; the same steps are made directly instead.
 * _init_presets is init_presets followed by an upgrade of presets stored with an older module version; that upgrade
 * already ran for every preset when the modules were loaded, and init_presets writes current versions, so it has
 * nothing to do and init_presets alone is the exact equivalent. Everything else that depends on the workflow (the
 * default module order, auto-applied modules, module defaults) reads the setting when an image is loaded. */
static void reload_pref_based_presets(void)
{
  for(GList *entry = darktable.iop; entry; entry = entry->next)
  {
    dt_iop_module_so_t *module = entry->data;
    if(!module->pref_based_presets) continue;
    sqlite3_stmt *statement = NULL;
    if(sqlite3_prepare_v2(dt_database_get(darktable.db),
                          "DELETE FROM data.presets WHERE writeprotect = 1 AND operation = ?1",
                          -1, &statement, NULL) == SQLITE_OK)
    {
      sqlite3_bind_text(statement, 1, module->op, -1, SQLITE_TRANSIENT);
      sqlite3_step(statement);
    }
    sqlite3_finalize(statement);
    if(module->init_presets) module->init_presets(module);
  }
}

dd_status dd_host_set_workflow(const char *workflow, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  gboolean known = FALSE;
  for(size_t i = 0; workflow && i < G_N_ELEMENTS(workflows); ++i) known |= !strcmp(workflow, workflows[i]);
  if(lifecycle != READY || active_handle)
    status = result(error, DD_INVALID_STATE, "Engine must be ready with no open image");
  else if(!known)
    status = result(error, DD_INVALID_ARGUMENT, "Unknown workflow");
  else
  {
    if(!dt_conf_is_equal("plugins/darkroom/workflow", workflow))
    {
      dt_conf_set_string("plugins/darkroom/workflow", workflow);
      reload_pref_based_presets();
    }
    status = result(error, DD_OK, "Workflow: %s", workflow);
  }
  G_UNLOCK(engine);
  return status;
}

int dd_exif_orientation(const char *path); /* droidtable_preview.cc */

dd_status dd_host_embedded_preview(const char *raw, const char *output, int32_t *orientation_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  uint8_t *buffer = NULL;
  size_t size = 0;
  char *mime = NULL;
  if(lifecycle != READY)
    status = result(error, DD_INVALID_STATE, "Engine must be ready for an embedded preview");
  else if(!absolute_path(raw) || !absolute_path(output) || !orientation_out)
    status = result(error, DD_INVALID_ARGUMENT, "Absolute RAW and output paths and an orientation output are required");
  /* the lighttable's own call for an unaltered image (mipmap_cache.c _init_8 -> dt_imageio_large_thumbnail) */
  else if(dt_exif_get_thumbnail(raw, &buffer, &size, &mime) || !mime)
    status = result_at(error, DD_DECODE_FAILED, DD_STAGE_DECODE, 0, "The image has no embedded preview");
  else if(strcmp(mime, "image/jpeg") != 0)
    status = result_at(error, DD_DECODE_FAILED, DD_STAGE_DECODE, 0, "The embedded preview is %s, not a JPEG", mime);
  else
  {
    GError *write_error = NULL;
    if(!g_file_set_contents(output, (const gchar *)buffer, (gssize)size, &write_error))
    {
      status = result(error, DD_OUTPUT_FAILED, "Cannot write the embedded preview: %s",
                      write_error ? write_error->message : "unknown error");
      g_clear_error(&write_error);
    }
    else
    {
      dt_pthread_mutex_lock(&darktable.exiv2_threadsafe);
      *orientation_out = dd_exif_orientation(raw);
      dt_pthread_mutex_unlock(&darktable.exiv2_threadsafe);
      status = result(error, DD_OK, "Embedded preview: %zu bytes, orientation %d", size, (int)*orientation_out);
    }
  }
  free(buffer);
  free(mime);
  G_UNLOCK(engine);
  return status;
}

/* A RAW without a sidecar opens with the history darktable itself creates for a fresh import: default modules
 * and auto-applied presets, merged into the in-memory library by dt_dev_load_image (the same call the export
 * pipeline makes). That history is serialized once to an engine-private file, which then plays the role of the
 * opened sidecar: every later check (history report, semantic comparison, provenance) works on it unchanged. */
static dd_status generate_default_sidecar(dt_imgid_t id, char **path, dd_error *error)
{
  /* Desktop darktable labels auto-applied preset instances with the preset name (`_builtin_scene-referred default`)
   * while this setting is on. The engine keeps it off so that edits never rename instances, so it is switched on
   * only while the default history of a fresh import is created, to get the same sidecar as the desktop. */
  const gboolean previous_naming = dt_conf_get_bool("darkroom/ui/auto_module_name_update");
  dt_conf_set_bool("darkroom/ui/auto_module_name_update", TRUE);
  dt_develop_t develop;
  dt_dev_init(&develop, FALSE);
  dt_dev_load_image(&develop, id);
  dt_conf_set_bool("darkroom/ui/auto_module_name_update", previous_naming);
  const gboolean loaded = develop.iop != NULL && g_list_length(develop.history) > 0;
  dt_dev_cleanup(&develop);
  if(!loaded) return result(error, DD_IMPORT_FAILED, "Native engine created no default history for the RAW");

  char *file = g_build_filename(candidate_directory, "default-XXXXXX", NULL);
  int fd = g_mkstemp(file);
  GError *io_error = NULL;
  dd_status status = DD_OK;
  if(fd < 0 || !g_close(fd, &io_error))
    status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0, "Cannot create the engine-private default sidecar");
  else if(dt_exif_xmp_write(id, file, FALSE))
    status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0, "Native darktable XMP writer failed for the default history");
  g_clear_error(&io_error);
  if(status != DD_OK)
  {
    if(fd >= 0) g_unlink(file);
    g_free(file);
    return status;
  }
  *path = file;
  return DD_OK;
}

dd_status dd_host_open(const char *raw, const char *sidecar, dd_image_handle *image, dd_error *error)
{
  if(image) *image = 0;
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || active_handle)
    status = result(error, DD_INVALID_STATE, "Engine must be ready with no open image");
  else if(!image || !absolute_path(raw) || (sidecar && !absolute_path(sidecar)))
    status = result(error, DD_INVALID_ARGUMENT, "Image and result handle are required; a sidecar must be an absolute path or NULL");
  else if(!g_file_test(raw, G_FILE_TEST_IS_REGULAR))
    status = result_at(error, DD_IO_ERROR, DD_STAGE_INPUT, 0, "RAW image is not a readable regular file: %s", raw);
  else if(sidecar && !g_file_test(sidecar, G_FILE_TEST_IS_REGULAR))
    status = result_at(error, DD_IO_ERROR, DD_STAGE_SIDECAR, 0, "Sidecar is not a readable regular file: %s", sidecar);
  else if(sidecar && (status = validate_history(sidecar, NO_IMGID, error)) != DD_OK)
  {
    /* status already set */
  }
  else
  {
    char *directory = g_path_get_dirname(raw);
    dt_film_t film;
    dt_filmid_t film_id = dt_film_new(&film, directory);
    g_free(directory);
    dt_imgid_t id = dt_is_valid_filmid(film_id) ? dt_image_import(film_id, raw, TRUE, FALSE) : NO_IMGID;
    char *generated = NULL;
    if(!dt_is_valid_imgid(id))
      status = result(error, DD_IMPORT_FAILED, "Native RAW import failed");
    else if(!sidecar && (status = generate_default_sidecar(id, &generated, error)) != DD_OK)
    {
      /* status already set */
    }
    else
    {
      const char *source = sidecar ? sidecar : generated;
      gboolean failed = FALSE;
      dt_image_t *native_image = sidecar ? dt_image_cache_get(id, 'w') : NULL;
      if(sidecar && !native_image)
        status = result(error, DD_IMPORT_FAILED, "Native image cache lookup failed");
      else
      {
        if(sidecar)
        {
          failed = dt_exif_xmp_read(native_image, sidecar, FALSE);
          dt_image_cache_write_release(native_image, DT_IMAGE_CACHE_RELAXED);
        }
        if(failed)
          status = result(error, DD_INVALID_SIDECAR, "Native XMP import failed");
        else if((status = validate_history(source, id, error)) == DD_OK)
        {
          active_id = id;
          expected_sidecar = xmlReadFile(source, NULL, XML_PARSE_NONET);
          GError *io_error = NULL;
          if(!expected_sidecar || !expected_description()
             || !g_file_get_contents(source, &opened_sidecar_bytes, &opened_sidecar_size, &io_error))
            status = result(error, DD_INVALID_SIDECAR, "Cannot snapshot the opened sidecar");
          else status = restore_sidecar_provenance(error);
          g_clear_error(&io_error);
          if(status == DD_OK)
          {
            active_raw_path = g_strdup(raw);
            active_sidecar_path = g_strdup(source);
            active_sidecar_generated = !sidecar;
            generated = NULL; /* now owned by the active image, removed on close */
            *image = active_handle = next_handle++;
            status = result(error, DD_OK, sidecar ? "Opened image with current-version history"
                                                  : "Opened image with the default history of a fresh import");
          }
          else
          {
            xmlFreeDoc(expected_sidecar);
            expected_sidecar = NULL;
            g_clear_pointer(&opened_sidecar_bytes, g_free);
            active_id = NO_IMGID;
          }
        }
      }
      if(status != DD_OK) dt_image_remove(id);
    }
    if(generated)
    {
      g_unlink(generated);
      g_free(generated);
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_blending_operations(dd_image_handle image, char *out, size_t out_size, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the blending operations");
  else if(!out || out_size < 2)
    status = result(error, DD_INVALID_ARGUMENT, "The blending operations buffer is too small");
  else
  {
    /* the iop list is loaded by the edit develop (like every other query: lens defaults, edits, ...);
       without it active_develop.iop is empty right after the open */
    dd_history_report report;
    status = fill_history_report(&report, error);
    if(status == DD_OK) status = initialize_edit_develop(&report, error);
    if(status == DD_OK)
    {
      size_t used = 0;
      out[0] = '\0';
      for(GList *entry = active_develop.iop; entry; entry = entry->next)
      {
        const dt_iop_module_t *module = entry->data;
        if(!(module->flags() & IOP_FLAGS_SUPPORTS_BLENDING)) continue;
        const size_t len = strlen(module->op);
        if(used + len + 2 > out_size) break;
        if(used) out[used++] = ',';
        memcpy(out + used, module->op, len);
        used += len;
        out[used] = '\0';
      }
      status = result(error, DD_OK, "ok");
    }
  }
  G_UNLOCK(engine);
  return status;
}

/* rawprepare.c v2 params: the flat field mode (0 off, 1 embedded GainMap) is the last int of the 32 bytes */
#define DD_RAWPREPARE_PARAMS_SIZE 32
#define DD_RAWPREPARE_OFF_FLAT_FIELD 28

static dt_iop_module_t *edit_module(const char *operation)
{
  for(GList *entry = active_develop.iop; entry; entry = entry->next)
    if(!strcmp(((dt_iop_module_t *)entry->data)->op, operation)) return entry->data;
  return NULL;
}

static gboolean camera_in(const dt_profiled_colormatrix_t *table, const int count, const char *makermodel,
                          const gboolean ignore_case)
{
  for(int k = 0; k < count; k++)
    if(ignore_case ? !strcasecmp(makermodel, table[k].makermodel) : !strcmp(makermodel, table[k].makermodel))
      return TRUE;
  return FALSE;
}

dd_status dd_host_image_options(dd_image_handle image, char *out, size_t out_size, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the image options");
  else if(!out || out_size < 256)
    status = result(error, DD_INVALID_ARGUMENT, "The image options buffer is too small");
  else
  {
    dd_history_report report;
    status = fill_history_report(&report, error);
    if(status == DD_OK) status = initialize_edit_develop(&report, error);
    dt_iop_module_t *rawprepare = status == DD_OK ? edit_module("rawprepare") : NULL;
    dt_iop_module_t *demosaic = status == DD_OK ? edit_module("demosaic") : NULL;
    dt_iop_module_t *colorin = status == DD_OK ? edit_module("colorin") : NULL;
    if(status == DD_OK && (!rawprepare || !demosaic || !colorin))
      status = result(error, DD_MISSING_MODULE, "The rawprepare, demosaic or colorin module is not loaded");
    if(status == DD_OK)
    {
      /* the full image record like _dt_dev_load_raw: the sensor's filters are known once the raw is loaded */
      dt_mipmap_buffer_t buffer;
      dt_mipmap_cache_get(&buffer, active_id, DT_MIPMAP_FULL, DT_MIPMAP_BLOCKING, 'r');
      dt_mipmap_cache_release(&buffer);
      /* colorin's reload_defaults reads an embedded ICC profile into the image record (img->profile) */
      const dt_image_t *native_image = dt_image_cache_get(active_id, 'r');
      if(native_image)
      {
        active_develop.image_storage = *native_image;
        dt_image_cache_read_release(native_image);
      }
      dt_iop_reload_defaults(colorin);
      dt_iop_reload_defaults(rawprepare);
      dt_iop_reload_defaults(demosaic);
      gboolean embedded_icc = FALSE;
      const dt_image_t *cimg = dt_image_cache_get(active_id, 'r');
      if(cimg)
      {
        embedded_icc = cimg->profile != NULL;
        dt_image_cache_read_release(cimg);
      }
      const dt_image_t *img = &active_develop.image_storage;

      /* demosaic.c gui_changed: which method list (Bayer, X-Trans, 4-color Bayer, true monochrome) */
      const char *sensor = dt_image_is_mono_sraw(img) ? "mono"
                           : (img->flags & DT_IMAGE_4BAYER) ? "bayer4"
                           : img->buf_dsc.filters == 9u ? "xtrans" : "bayer";
      /* rawprepare.c gui_update (monochrome, sRaw) and reload_defaults (embedded gain maps apply by default) */
      const gboolean monochrome = (img->flags & (DT_IMAGE_MONOCHROME | DT_IMAGE_MONOCHROME_BAYER)) != 0;
      const gboolean sraw = (img->flags & DT_IMAGE_S_RAW) != 0;
      int32_t flat_field = 0;
      if(rawprepare->params_size == DD_RAWPREPARE_PARAMS_SIZE)
        memcpy(&flat_field, (const uint8_t *)rawprepare->default_params + DD_RAWPREPARE_OFF_FLAT_FIELD, sizeof(flat_field));

      /* colorin.c update_profile_list: the image-specific input profiles, in its order */
      GString *input = g_string_new(NULL);
      const dt_colorspaces_color_profile_type_t image_types[6]
          = { DT_COLORSPACE_EMBEDDED_ICC, DT_COLORSPACE_EMBEDDED_MATRIX, DT_COLORSPACE_STANDARD_MATRIX,
              DT_COLORSPACE_ENHANCED_MATRIX, DT_COLORSPACE_VENDOR_MATRIX, DT_COLORSPACE_ALTERNATE_MATRIX };
      const gboolean offered[6]
          = { embedded_icc, dt_is_valid_colormatrix(img->d65_color_matrix[0]),
              dt_is_valid_colormatrix(img->adobe_XYZ_to_CAM[0][0]) && !(img->flags & DT_IMAGE_4BAYER),
              camera_in(dt_profiled_colormatrices, dt_profiled_colormatrix_cnt, img->camera_makermodel, TRUE),
              camera_in(dt_vendor_colormatrices, dt_vendor_colormatrix_cnt, img->camera_makermodel, FALSE),
              camera_in(dt_alternate_colormatrices, dt_alternate_colormatrix_cnt, img->camera_makermodel, FALSE) };
      for(int k = 0; k < 6; k++)
        if(offered[k]) g_string_append_printf(input, "%s%d", input->len ? "," : "", (int)image_types[k]);

      const int written
          = snprintf(out, out_size,
                     "raw=%d\ndemosaic=%d\nsensor=%s\nmonochrome=%d\nsraw=%d\ngainmaps=%d\ninput=%s\nlabout=%d\n",
                     rawprepare->default_enabled ? 1 : 0, demosaic->default_enabled ? 1 : 0, sensor,
                     monochrome ? 1 : 0, sraw ? 1 : 0, flat_field == 1 ? 1 : 0, input->str,
                     dt_conf_get_bool("allow_lab_output") ? 1 : 0);
      g_string_free(input, TRUE);
      status = written < 0 || (size_t)written >= out_size
                   ? result(error, DD_INVALID_ARGUMENT, "The image options buffer is too small")
                   : result(error, DD_OK, "ok");
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_get_history_report(dd_image_handle image, dd_history_report *report, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for history report");
  else if(!report)
    status = result(error, DD_INVALID_ARGUMENT, "History report output is required");
  else
    status = fill_history_report(report, error);
  G_UNLOCK(engine);
  return status;
}

/* exposure.c v7 params layout (28 bytes), as ModuleLayouts.EXPOSURE_* mirrors it. */
#define DD_EXP_PARAMS_SIZE 28
#define DD_EXP_OFF_COMP_BIAS 20
#define DD_EXP_OFF_COMP_HL 24

/* exposure.c's white/exposure conversion macros. */
#define dd_exposure2white(x) exp2f(-(x))
#define dd_white2exposure(x) (-log2f(fmaxf(1e-20f, (x))))

/* colorbalancergb.c v5 params layout (132 bytes), as ModuleLayouts.COLOR_BALANCE_RGB mirrors it. */
#define DD_CB_PARAMS_SIZE 132
#define DD_CB_OFF_WHITE_FULCRUM (13 * 4)

/* Shared pick-box sampling for the region-based auto computations (exposure, color balance rgb): the box
 * (normalized to the displayed preview) is mapped back through the distort transforms to [op]'s pipe
 * input, the pipe runs once with that module and everything after it disabled, and the box's mean there
 * is what desktop's color picker would read at the module's input. The engine lock must be held.
 * [priority] < 0 takes the module's first instance, otherwise the instance with that multi_priority. With [stats]
 * the box is also measured like desktop's area picker with DT_COLOR_PICKER_DENOISE (dt_color_picker_helper:
 * B-spline denoised, mean/min/max per channel); [mean_rgb] stays the plain box mean of the existing pickers.
 * On success [module_out] is the module and [mean_rgb] the box's mean linear RGB at its input. With [extremes]
 * (DD_PICK_EXTREMES_COUNT floats) the box's undenoised per-pixel extremes are measured too, like rgblevels.c
 * _auto_levels reads its input: per channel the min (0..2) and max (3..5) of the values >= 0, then for every RGB norm
 * DT_RGB_NORM_LUMINANCE..DT_RGB_NORM_POWER (dt_rgb_norm with the pipe work profile) the min and max of the values
 * >= 0 (6 + 2 * (norm - 1) and the next); FLT_MAX / -FLT_MAX where no value qualifies. */
static dd_status pick_box_sample(const char *op, int32_t params_size, int32_t priority, const double box[4],
                                 lib_colorpicker_stats *stats, dt_iop_module_t **module_out,
                                 dt_aligned_pixel_t mean_rgb, float *extremes, dd_error *error)
{
  dd_status status = DD_OK;
  if(!preview.ready)
    status = create_preview(0, error);
  if(status != DD_OK)
    return status;

  dt_iop_module_t *module = NULL;
  for(GList *entry = preview.dev.iop; entry; entry = entry->next)
  {
    dt_iop_module_t *candidate = entry->data;
    if(strcmp(candidate->op, op)) continue;
    if(priority >= 0)
    {
      if(candidate->multi_priority == priority) { module = candidate; break; }
      continue;
    }
    if(candidate->instance == 0) { module = candidate; break; }
    if(!module) module = candidate;
  }
  if(!module)
    status = result(error, DD_MISSING_MODULE, "The %s module is not loaded", op);
  else if(module->params_size != params_size)
    status = result(error, DD_UNSUPPORTED_MODULE_VERSION, "Unsupported %s params size", op);
  else
  {
    /* one plain run first, so the pipe has its processed dimensions */
    uint16_t *warmup = NULL;
    int warmup_w = 0, warmup_h = 0;
    status = process_preview(1024, &warmup, &warmup_w, &warmup_h, NULL, 0, error);
    g_free(warmup);

    if(status == DD_OK)
    {
      /* Map the box like the desktop picker does: displayed-preview-normalized -> pipe input ->
       * module coordinates at the pipe's current scale. */
      float corners[8];
      const float corners_norm[8] = {
        (float)box[0], (float)box[1], (float)box[2], (float)box[1],
        (float)box[2], (float)box[3], (float)box[0], (float)box[3],
      };
      for(int k = 0; k < 8; k += 2)
      {
        corners[k] = preview.pipe.processed_width * corners_norm[k];
        corners[k + 1] = preview.pipe.processed_height * corners_norm[k + 1];
      }
      dt_dev_pixelpipe_t *saved_preview_pipe = preview.dev.preview_pipe;
      preview.dev.preview_pipe = &preview.pipe;
      gboolean back_ok = dt_dev_distort_backtransform(&preview.dev, corners, 4);
      if(back_ok)
        back_ok = dt_dev_distort_transform_plus(&preview.dev, &preview.pipe, module->iop_order,
                                                DT_DEV_TRANSFORM_DIR_BACK_INCL, corners, 4);
      preview.dev.preview_pipe = saved_preview_pipe;
      if(!back_ok)
        status = result(error, DD_EXPORT_FAILED, "Cannot map the pick box into the image");
      else
      {
        /* sort the 4 corners into a box, like dt_color_picker_box */
        int box_px[4];
        {
          float xs[4], ys[4];
          for(int k = 0; k < 4; k++) { xs[k] = corners[2 * k]; ys[k] = corners[2 * k + 1]; }
          /* average of 2 lowest and 2 highest, as dt_color_picker_box does */
          for(int i = 0; i < 4; i++) for(int j = i + 1; j < 4; j++)
            if(xs[j] < xs[i]) { float t = xs[i]; xs[i] = xs[j]; xs[j] = t; }
          for(int i = 0; i < 4; i++) for(int j = i + 1; j < 4; j++)
            if(ys[j] < ys[i]) { float t = ys[i]; ys[i] = ys[j]; ys[j] = t; }
          box_px[0] = (int)roundf(0.5f * (xs[0] + xs[1]));
          box_px[1] = (int)roundf(0.5f * (ys[0] + ys[1]));
          box_px[2] = (int)roundf(0.5f * (xs[2] + xs[3]));
          box_px[3] = (int)roundf(0.5f * (ys[2] + ys[3]));
        }

        /* Run the pipe with the module and everything after it disabled, so its output is
         * exactly the module's input; then average the box there (what the picker would do). */
        GList *disabled = NULL;
        for(GList *node = preview.pipe.nodes; node; node = node->next)
        {
          dt_dev_pixelpipe_iop_t *piece = node->data;
          if(piece->module->iop_order >= module->iop_order && piece->enabled)
          {
            piece->enabled = FALSE;
            disabled = g_list_prepend(disabled, piece);
          }
        }
        preview.pipe.status = DT_DEV_PIXELPIPE_DIRTY;
        uint16_t *pixels = NULL;
        int width = 0, height = 0;
        status = process_preview(1024, &pixels, &width, &height, NULL, 0, error);
        const float *backbuf = (const float *)preview.pipe.backbuf;
        if(status == DD_OK && (!backbuf || width < 1 || height < 1))
          status = result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "No pixels at the module input");
        if(status == DD_OK)
        {
          /* the box is in the module input's full-resolution coordinates; the buffer is that input scaled down to
             the preview size (the pipe ran with the module and everything after it disabled) */
          const float sx = preview.pipe.processed_width > 0 ? (float)width / preview.pipe.processed_width : 1.0f;
          const float sy = preview.pipe.processed_height > 0 ? (float)height / preview.pipe.processed_height : 1.0f;
          box_px[0] = (int)floorf(box_px[0] * sx);
          box_px[1] = (int)floorf(box_px[1] * sy);
          box_px[2] = (int)ceilf(box_px[2] * sx);
          box_px[3] = (int)ceilf(box_px[3] * sy);
          int x0 = CLAMP(box_px[0], 0, width - 1), y0 = CLAMP(box_px[1], 0, height - 1);
          int x1 = CLAMP(box_px[2], x0 + 1, width), y1 = CLAMP(box_px[3], y0 + 1, height);
          double sum[3] = { 0.0, 0.0, 0.0 };
          long count = 0;
          for(int y = y0; y < y1; y++)
            for(int x = x0; x < x1; x++)
            {
              const float *px = backbuf + 4 * ((size_t)y * width + x);
              sum[0] += px[0]; sum[1] += px[1]; sum[2] += px[2];
              count++;
            }
          if(count == 0)
            status = result(error, DD_DECODE_FAILED, "The pick box contains no pixels");
          else
          {
            mean_rgb[0] = (float)(sum[0] / count);
            mean_rgb[1] = (float)(sum[1] / count);
            mean_rgb[2] = (float)(sum[2] / count);
            mean_rgb[3] = 0.0f;
            if(stats)
            {
              /* desktop's area picker on the module input: the same box, an RGB buffer read in RGB */
              const dt_iop_buffer_dsc_t dsc = { .channels = 4, .datatype = TYPE_FLOAT };
              const dt_iop_roi_t roi = { .x = 0, .y = 0, .width = width, .height = height, .scale = 1.0f };
              const int picker_box[4] = { x0, y0, x1, y1 };
              dt_color_picker_helper(&dsc, backbuf, &roi, picker_box, TRUE, *stats, IOP_CS_RGB, IOP_CS_RGB, NULL);
            }
            if(extremes)
            {
              const dt_iop_order_iccprofile_info_t *work = dt_ioppr_get_pipe_work_profile_info(&preview.pipe);
              for(int c = 0; c < 3; c++)
              {
                extremes[c] = FLT_MAX;
                extremes[3 + c] = -FLT_MAX;
              }
              for(int k = 6; k < DD_PICK_EXTREMES_COUNT; k += 2)
              {
                extremes[k] = FLT_MAX;
                extremes[k + 1] = -FLT_MAX;
              }
              for(int y = y0; y < y1; y++)
                for(int x = x0; x < x1; x++)
                {
                  const float *px = backbuf + 4 * ((size_t)y * width + x);
                  for(int c = 0; c < 3; c++)
                    if(px[c] >= 0.f)
                    {
                      extremes[c] = fminf(extremes[c], px[c]);
                      extremes[3 + c] = fmaxf(extremes[3 + c], px[c]);
                    }
                  for(int norm = DT_RGB_NORM_LUMINANCE; norm <= DT_RGB_NORM_POWER; norm++)
                  {
                    const float value = dt_rgb_norm(px, norm, work);
                    if(value >= 0.f)
                    {
                      const int k = 6 + 2 * (norm - DT_RGB_NORM_LUMINANCE);
                      extremes[k] = fminf(extremes[k], value);
                      extremes[k + 1] = fmaxf(extremes[k + 1], value);
                    }
                  }
                }
            }
            *module_out = module;
            status = result(error, DD_OK, "Pick box sampled");
          }
        }
        g_free(pixels);
        for(GList *node = disabled; node; node = node->next)
          ((dt_dev_pixelpipe_iop_t *)node->data)->enabled = TRUE;
        g_list_free(disabled);
        preview.pipe.status = DT_DEV_PIXELPIPE_DIRTY;
      }
    }
  }
  return status;
}

/* pick_box_sample for the first instance, without picker statistics (exposure, color balance rgb, harmonizer). */
static dd_status pick_box_mean_rgb(const char *op, int32_t params_size, const double box[4],
                                   dt_iop_module_t **module_out, dt_aligned_pixel_t mean_rgb, dd_error *error)
{
  return pick_box_sample(op, params_size, -1, box, NULL, module_out, mean_rgb, NULL, error);
}

/* The picked box's mean RGB converted to XYZ with the pipe input profile, like the desktop picker. */
static dd_status pick_box_mean_xyz(const dt_aligned_pixel_t rgb, dt_aligned_pixel_t XYZ_out, dd_error *error)
{
  const dt_iop_order_iccprofile_info_t *input_profile = dt_ioppr_get_pipe_input_profile_info(&preview.pipe);
  if(!input_profile)
    return result(error, DD_MISSING_RESOURCE, "No pipe input profile for the pick");
  dot_product(rgb, input_profile->matrix_in, XYZ_out);
  return DD_OK;
}

/* Computes the spot-CORRECT exposure of a picked region like desktop's _auto_set_exposure: the box
 * (normalized to the displayed preview) is sampled at the exposure module's pipe input (see
 * pick_box_mean_rgb), and the picked color gives EV = log2(Y_target / Y_picked) plus the bias
 * compensations. */
dd_status dd_host_exposure_auto(dd_image_handle image, const double box[4], double target_l,
                                double *ev_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for exposure auto");
  else if(!box || !ev_out)
    status = result(error, DD_INVALID_ARGUMENT, "Pick box and output are required");
  else if(!(box[0] >= 0.0 && box[1] >= 0.0 && box[2] > box[0] && box[3] > box[1] && box[2] <= 1.0 && box[3] <= 1.0))
    status = result(error, DD_INVALID_ARGUMENT, "The pick box must be normalized (0..1) and non-empty");
  else
  {
    dt_iop_module_t *module = NULL;
    dt_aligned_pixel_t rgb, XYZ;
    status = pick_box_mean_rgb("exposure", DD_EXP_PARAMS_SIZE, box, &module, rgb, error);
    if(status == DD_OK)
      status = pick_box_mean_xyz(rgb, XYZ, error);
    if(status == DD_OK)
    {
      dt_aligned_pixel_t Lch_target = { (float)target_l, 0.0f, 0.0f, 0.0f };
      dt_aligned_pixel_t Lab_target, XYZ_target;
      dt_LCH_2_Lab(Lch_target, Lab_target);
      dt_Lab_to_XYZ(Lab_target, XYZ_target);

      float white = XYZ[1] / XYZ_target[1];
      float expo = -dd_white2exposure(white);
      const uint8_t *params = (const uint8_t *)module->params;
      int comp_bias, comp_hl;
      memcpy(&comp_bias, params + DD_EXP_OFF_COMP_BIAS, 4);
      memcpy(&comp_hl, params + DD_EXP_OFF_COMP_HL, 4);
      if(comp_bias && preview.dev.image_storage.exif_exposure_bias != DT_EXIF_TAG_UNINITIALIZED)
        expo -= CLAMP(preview.dev.image_storage.exif_exposure_bias, -5.0f, 5.0f);
      if(comp_hl && preview.dev.image_storage.exif_highlight_preservation > 0.0f)
        expo += CLAMP(preview.dev.image_storage.exif_highlight_preservation, -1.0f, 4.0f);
      white = dd_exposure2white(-expo);
      *ev_out = dd_white2exposure(white);
      status = result(error, DD_OK, "Exposure auto computed");
    }
  }
  G_UNLOCK(engine);
  return status;
}

/* Computes the color balance rgb mask fulcrums of a picked region, sampled at the colorbalancergb
 * module's pipe input like dd_host_exposure_auto does for the exposure module: DD_CB_FULCRUM_WHITE
 * gives the white fulcrum in EV (log2 of the region's luminance Y, so the picked region becomes the
 * white point 2^EV), DD_CB_FULCRUM_GRAY the contrast gray fulcrum (the region's Y relative to the
 * module's current white fulcrum, a 0..1 fraction). */
dd_status dd_host_color_balance_auto(dd_image_handle image, const double box[4], int32_t fulcrum,
                                     double *value_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for color balance auto");
  else if(!box || !value_out)
    status = result(error, DD_INVALID_ARGUMENT, "Pick box and output are required");
  else if(fulcrum != DD_CB_FULCRUM_WHITE && fulcrum != DD_CB_FULCRUM_GRAY)
    status = result(error, DD_INVALID_ARGUMENT, "Unknown fulcrum selector");
  else if(!(box[0] >= 0.0 && box[1] >= 0.0 && box[2] > box[0] && box[3] > box[1] && box[2] <= 1.0 && box[3] <= 1.0))
    status = result(error, DD_INVALID_ARGUMENT, "The pick box must be normalized (0..1) and non-empty");
  else
  {
    dt_iop_module_t *module = NULL;
    dt_aligned_pixel_t rgb, XYZ;
    status = pick_box_mean_rgb("colorbalancergb", DD_CB_PARAMS_SIZE, box, &module, rgb, error);
    if(status == DD_OK)
      status = pick_box_mean_xyz(rgb, XYZ, error);
    if(status == DD_OK)
    {
      const float y = XYZ[1];
      if(fulcrum == DD_CB_FULCRUM_WHITE)
        *value_out = log2(fmax(1e-20, (double)y));
      else
      {
        float white_fulcrum = 0.0f;
        memcpy(&white_fulcrum, (const uint8_t *)module->params + DD_CB_OFF_WHITE_FULCRUM, 4);
        *value_out = (double)y / (double)exp2f(white_fulcrum);
      }
      status = result(error, DD_OK, "Color balance auto computed");
    }
  }
  G_UNLOCK(engine);
  return status;
}

/* colorharmonizer v1 params layout (60 bytes), as ModuleLayouts.COLOR_HARMONIZER mirrors it. */
#define DD_CH_PARAMS_SIZE 60

dd_status dd_host_hue_auto(dd_image_handle image, const double box[4], double *hue_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for hue auto");
  else if(!box || !hue_out)
    status = result(error, DD_INVALID_ARGUMENT, "Pick box and output are required");
  else if(!(box[0] >= 0.0 && box[1] >= 0.0 && box[2] > box[0] && box[3] > box[1] && box[2] <= 1.0 && box[3] <= 1.0))
    status = result(error, DD_INVALID_ARGUMENT, "The pick box must be normalized (0..1) and non-empty");
  else
  {
    dt_iop_module_t *module = NULL;
    dt_aligned_pixel_t rgb;
    status = pick_box_mean_rgb("colorharmonizer", DD_CH_PARAMS_SIZE, box, &module, rgb, error);
    if(status == DD_OK)
    {
      /* mean linear Rec709 -> XYZ (D65) -> xyY -> UCS UV*' -> hue angle */
      const dt_aligned_pixel_t XYZ = {
        0.4124564f * rgb[0] + 0.3575761f * rgb[1] + 0.1804375f * rgb[2],
        0.2126729f * rgb[0] + 0.7151522f * rgb[1] + 0.0721750f * rgb[2],
        0.0193339f * rgb[0] + 0.1191920f * rgb[1] + 0.9503041f * rgb[2], 0.f };
      dt_aligned_pixel_t xyY = { 0.f };
      dt_D65_XYZ_to_xyY(XYZ, xyY);
      float uv_star[2];
      xyY_to_dt_UCS_UV(xyY, uv_star);
      /* the module stores (JCH hue + pi) / 2pi as the [0,1) fraction, see _picked_color_to_hue */
      float h = (atan2f(uv_star[1], uv_star[0]) + M_PI_F) / DT_2PI_F;
      if(h >= 1.f) h -= 1.f;
      *hue_out = (double)h;
      status = result(error, DD_OK, "Hue auto computed");
    }
  }
  G_UNLOCK(engine);
  return status;
}

/* agx.c v7 params size (144 bytes), as ModuleLayouts.AGX mirrors it. */
#define DD_AGX_PARAMS_SIZE 144

dd_status dd_host_agx_pick(dd_image_handle image, const double box[4], int32_t priority, int32_t stat,
                           double *value_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the AgX pick");
  else if(!box || !value_out)
    status = result(error, DD_INVALID_ARGUMENT, "Pick box and output are required");
  else if(priority < 0)
    status = result(error, DD_INVALID_ARGUMENT, "The AgX instance priority must not be negative");
  else if(stat != DD_AGX_PICK_MIN && stat != DD_AGX_PICK_MAX && stat != DD_AGX_PICK_LUMINANCE)
    status = result(error, DD_INVALID_ARGUMENT, "Unknown AgX pick statistic");
  else if(!(box[0] >= 0.0 && box[1] >= 0.0 && box[2] > box[0] && box[3] > box[1] && box[2] <= 1.0 && box[3] <= 1.0))
    status = result(error, DD_INVALID_ARGUMENT, "The pick box must be normalized (0..1) and non-empty");
  else
  {
    dt_iop_module_t *module = NULL;
    dt_aligned_pixel_t mean;
    lib_colorpicker_stats stats;
    status = pick_box_sample("agx", DD_AGX_PARAMS_SIZE, priority, box, &stats, &module, mean, NULL, error);
    if(status == DD_OK)
    {
      if(stat == DD_AGX_PICK_MIN)
        *value_out = (double)fminf(stats[DT_PICK_MIN][0], fminf(stats[DT_PICK_MIN][1], stats[DT_PICK_MIN][2]));
      else if(stat == DD_AGX_PICK_MAX)
        *value_out = (double)fmaxf(stats[DT_PICK_MAX][0], fmaxf(stats[DT_PICK_MAX][1], stats[DT_PICK_MAX][2]));
      else
      {
        /* agx.c _luminance_from_profile with the pipe's work profile (color_picker_apply) */
        const dt_iop_order_iccprofile_info_t *profile = dt_ioppr_get_pipe_work_profile_info(&preview.pipe);
        if(!profile)
          status = result(error, DD_MISSING_RESOURCE, "No pipe work profile for the AgX pick");
        else
          *value_out = (double)dt_ioppr_get_rgb_matrix_luminance(stats[DT_PICK_MEAN], profile->matrix_in,
                                                                 profile->lut_in, profile->unbounded_coeffs_in,
                                                                 profile->lutsize, profile->nonlinearlut);
      }
      if(status == DD_OK) status = result(error, DD_OK, "AgX pick computed");
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_effective_exposure(dd_image_handle image, double *ev_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the effective exposure");
  else if(!ev_out)
    status = result(error, DD_INVALID_ARGUMENT, "Exposure output is required");
  else
  {
    if(!preview.ready) status = create_preview(0, error);
  }
  if(status == DD_OK)
  {
    /* The preview dev's modules keep their defaults (dt_dev_load_image does not pop the history); the synched pipe
     * pieces carry the history's state. imageop.c _find_preferred_instance(enabled required, prefer unmasked,
     * prefer first), walking the pipe backwards so the first instance wins a tie. */
    dt_dev_pixelpipe_synch_all(&preview.pipe, &preview.dev);
    const dt_dev_pixelpipe_iop_t *best = NULL;
    int best_score = -1;
    for(GList *node = g_list_last(preview.pipe.nodes); node; node = g_list_previous(node))
    {
      const dt_dev_pixelpipe_iop_t *piece = node->data;
      if(strcmp(piece->module->op, "exposure") || piece->module->iop_order == INT_MAX || !piece->enabled || !piece->data)
        continue;
      const dt_develop_blend_params_t *blend = piece->blendop_data;
      const gboolean no_mask = !blend || blend->mask_mode == DEVELOP_MASK_DISABLED || blend->mask_mode == DEVELOP_MASK_ENABLED;
      const int score = no_mask ? 2 : 0;
      if(score + 1 > best_score) { best_score = score; best = piece; }
    }
    double ev = 0.0;
    if(best && best->module->params_size == DD_EXP_PARAMS_SIZE)
    {
      /* exposure.c commit_params leaves the effective exposure (the user exposure minus the camera bias plus the
       * highlight preservation, as its GUI caches it) in the piece data, which starts with the params struct */
      float exposure;
      memcpy(&exposure, (const uint8_t *)best->data + 8, 4);
      ev = exposure;
    }    *ev_out = ev;
    status = result(error, DD_OK, "Effective exposure computed");
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_module_defaults(dd_image_handle image, const char *operation, int32_t priority, uint8_t *out,
                                  uint32_t out_size, uint32_t *size_out, uint32_t *modversion_out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for module defaults");
  else if(!operation || !*operation || !out || !size_out || !modversion_out || priority < 0)
    status = result(error, DD_INVALID_ARGUMENT, "Operation, a priority >= 0 and outputs are required for module defaults");
  else if(!supported_edit_operation(operation))
    status = result(error, DD_UNSUPPORTED_EDIT, "Defaults are only reported for editable modules");
  else
  {
    dd_history_report report;
    status = fill_history_report(&report, error);
    if(status == DD_OK) status = initialize_edit_develop(&report, error);
    if(status == DD_OK)
    {
      /* the full image record, EXIF included, like _dt_dev_load_raw and dd_host_lens_defaults */
      const dt_image_t *native_image = dt_image_cache_get(active_id, 'r');
      if(native_image)
      {
        active_develop.image_storage = *native_image;
        dt_image_cache_read_release(native_image);
      }
      dt_iop_module_t *module = NULL;
      for(GList *entry = active_develop.iop; entry && !module; entry = entry->next)
        if(!strcmp(((dt_iop_module_t *)entry->data)->op, operation)) module = entry->data;
      if(!module)
        status = result(error, DD_MISSING_MODULE, "The %s module is not loaded", operation);
      else if((uint32_t)module->params_size > out_size)
        status = result(error, DD_INVALID_ARGUMENT, "The defaults output buffer is too small");
      else if(priority == 0)
      {
        dt_iop_reload_defaults(module);
        memcpy(out, module->default_params, module->params_size);
        *size_out = (uint32_t)module->params_size;
        *modversion_out = (uint32_t)module->so->version();
        status = result(error, DD_OK, "Module defaults computed");
      }
      else
      {
        /* desktop's "new instance" (dt_iop_gui_duplicate -> dt_dev_module_duplicate, then dt_iop_gui_init ->
         * reload_defaults): a module of the same .so with its multi_priority, placed right after the base instance
         * (dt_ioppr_move_iop_after), so reload_defaults sees a later, not-first instance (exposure: no +0.7 EV, no
         * bias or highlight preservation compensation). The temporary module leaves the develop again. */
        dt_iop_module_t *added = calloc(1, sizeof(dt_iop_module_t));
        /* dt_iop_load_module frees the module itself when it fails */
        if(!added || dt_iop_load_module(added, module->so, &active_develop))
          status = result(error, DD_MISSING_MODULE, "The %s module could not be instantiated", operation);
        else
        {
          added->instance = module->instance;
          added->multi_priority = priority;
          GList *base_link = g_list_find(active_develop.iop, module);
          active_develop.iop = g_list_insert_before(active_develop.iop, base_link ? base_link->next : NULL, added);
          dt_iop_reload_defaults(added);
          memcpy(out, added->default_params, added->params_size);
          *size_out = (uint32_t)added->params_size;
          *modversion_out = (uint32_t)added->so->version();
          active_develop.iop = g_list_remove(active_develop.iop, added);
          dt_iop_cleanup_module(added);
          free(added);
          status = result(error, DD_OK, "Module defaults of a new instance computed");
        }
      }
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_pick_stats(dd_image_handle image, const char *operation, int32_t priority, const double box[4],
                             float out[DD_PICK_STATS_COUNT], dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the pick statistics");
  else if(!operation || !*operation || !box || !out || priority < 0)
    status = result(error, DD_INVALID_ARGUMENT, "Operation, priority, pick box and output are required");
  else if(!supported_edit_operation(operation))
    status = result(error, DD_UNSUPPORTED_EDIT, "Pick statistics are only measured for editable modules");
  else if(!(box[0] >= 0.0 && box[1] >= 0.0 && box[2] > box[0] && box[3] > box[1] && box[2] <= 1.0 && box[3] <= 1.0))
    status = result(error, DD_INVALID_ARGUMENT, "The pick box must be normalized (0..1) and non-empty");
  else
  {
    dt_iop_module_t *target = NULL;
    if(!preview.ready) status = create_preview(0, error);
    if(status == DD_OK)
    {
      for(GList *entry = preview.dev.iop; entry && !target; entry = entry->next)
      {
        dt_iop_module_t *candidate = entry->data;
        if(!strcmp(candidate->op, operation) && candidate->multi_priority == priority) target = candidate;
      }
      if(!target) status = result(error, DD_MISSING_MODULE, "No such module instance in the preview pipe");
    }
    if(status == DD_OK)
    {
      dt_iop_module_t *module = NULL;
      dt_aligned_pixel_t mean;
      lib_colorpicker_stats stats;
      status = pick_box_sample(operation, target->params_size, priority, box, &stats, &module, mean, out + 12, error);
      if(status == DD_OK)
      {
        for(int c = 0; c < 3; c++)
        {
          out[c] = stats[DT_PICK_MEAN][c];
          out[3 + c] = stats[DT_PICK_MIN][c];
          out[6 + c] = stats[DT_PICK_MAX][c];
        }
        const dt_iop_order_iccprofile_info_t *profile = dt_ioppr_get_pipe_work_profile_info(&preview.pipe);
        if(!profile)
          status = result(error, DD_MISSING_RESOURCE, "No pipe work profile for the pick statistics");
        else
        {
          /* the luminance of the mean, min and max vectors (rgbcurve.c _add_node_from_picker in the linked mode) */
          for(int k = 0; k < 3; k++)
            out[9 + k] = dt_ioppr_get_rgb_matrix_luminance(stats[k == 0 ? DT_PICK_MEAN : k == 1 ? DT_PICK_MIN : DT_PICK_MAX],
                                                           profile->matrix_in, profile->lut_in,
                                                           profile->unbounded_coeffs_in, profile->lutsize,
                                                           profile->nonlinearlut);
          status = result(error, DD_OK, "Pick statistics computed");
        }
      }
    }
  }
  G_UNLOCK(engine);
  return status;
}

/* Fills [grid] x [grid] points (row-major, y outer) spaced evenly over 0..1 and scaled by [w] x [h]. */
static void mask_grid_points(float *points, uint32_t grid, float w, float h)
{
  for(uint32_t j = 0; j < grid; j++)
    for(uint32_t i = 0; i < grid; i++)
    {
      const size_t k = 2 * ((size_t)j * grid + i);
      points[k] = w * (float)i / (float)(grid - 1);
      points[k + 1] = h * (float)j / (float)(grid - 1);
    }
}

/* The grid map of dd_host_mask_geometry ([operation] NULL: pipe input, DIR_ALL) or dd_host_module_geometry (the
 * module instance's own buffer, piece->buf_out, mapped through the modules after it: DIR_FORW_EXCL at its iop_order,
 * as graduatednd.c's _set_grad_from_points/_set_points_from_grad do). */
static dd_status geometry_grid(dd_image_handle image, const char *operation, int32_t priority, uint32_t grid,
                               float *out, uint32_t out_count, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  const size_t count = (size_t)grid * grid;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the mask geometry");
  else if(!out || grid < DD_MASK_GRID_MIN || grid > DD_MASK_GRID_MAX || out_count != DD_MASK_GEOMETRY_COUNT(grid))
    status = result(error, DD_INVALID_ARGUMENT, "The mask geometry needs a grid of %d..%d and a matching buffer",
                    DD_MASK_GRID_MIN, DD_MASK_GRID_MAX);
  else if(operation && (!*operation || priority < 0))
    status = result(error, DD_INVALID_ARGUMENT, "The module geometry needs an operation and a priority >= 0");
  else if(!preview.ready)
    status = create_preview(0, error);
  float *points = NULL;
  if(status == DD_OK)
  {
    /* the same pipe state the next preview renders: history synched, full-scale dimensions */
    dt_dev_pixelpipe_t *pipe = &preview.pipe;
    dt_dev_pixelpipe_synch_all(pipe, &preview.dev);
    apply_focus_skip(pipe);
    dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                    &pipe->processed_width, &pipe->processed_height);
    float iw = pipe->iwidth, ih = pipe->iheight;
    const float pw = pipe->processed_width, ph = pipe->processed_height;
    double iop_order = 0.0;
    dt_dev_transform_direction_t direction = DT_DEV_TRANSFORM_DIR_ALL;
    if(operation)
    {
      dt_iop_module_t *module = NULL;
      for(GList *entry = preview.dev.iop; entry && !module; entry = entry->next)
      {
        dt_iop_module_t *candidate = entry->data;
        if(!strcmp(candidate->op, operation) && candidate->multi_priority == priority) module = candidate;
      }
      const dt_dev_pixelpipe_iop_t *piece = module ? dt_dev_distort_get_iop_pipe(&preview.dev, pipe, module) : NULL;
      if(!piece)
        status = result(error, DD_UNSUPPORTED_EDIT, "No such module instance in the preview pipe");
      else
      {
        iw = piece->buf_out.width;
        ih = piece->buf_out.height;
        iop_order = module->iop_order;
        direction = DT_DEV_TRANSFORM_DIR_FORW_EXCL;
      }
    }
    if(status == DD_OK) points = g_try_malloc(sizeof(float) * 2 * count);
    if(status == DD_OK && (iw < 1.f || ih < 1.f || pw < 1.f || ph < 1.f))
      status = result(error, DD_EXPORT_FAILED, "The preview pipe has no dimensions");
    else if(status == DD_OK && !points)
      status = result(error, DD_MEMORY_FAILED, "Cannot allocate the mask geometry grid");
    else if(status == DD_OK)
    {
      out[0] = iw;
      out[1] = ih;
      out[2] = pw;
      out[3] = ph;
      float *forward = out + 4;
      float *backward = forward + 2 * count;
      /* Forms are stored normalized by the pipe input (circle.c: backtransform, then / iwidth, iheight) and drawn
       * through every distorting module (dt_dev_distort_transform, DIR_ALL), as darktable's mask GUI does; a module
       * frame goes only through the modules after the instance (DIR_FORW_EXCL). */
      dt_dev_pixelpipe_t *saved_preview_pipe = preview.dev.preview_pipe;
      preview.dev.preview_pipe = pipe;
      mask_grid_points(points, grid, iw, ih);
      gboolean ok = dt_dev_distort_transform_plus(&preview.dev, pipe, iop_order, direction, points, count);
      for(size_t k = 0; ok && k < count; k++)
      {
        forward[2 * k] = points[2 * k] / pw;
        forward[2 * k + 1] = points[2 * k + 1] / ph;
      }
      mask_grid_points(points, grid, pw, ph);
      if(ok) ok = dt_dev_distort_backtransform_plus(&preview.dev, pipe, iop_order, direction, points, count);
      for(size_t k = 0; ok && k < count; k++)
      {
        backward[2 * k] = points[2 * k] / iw;
        backward[2 * k + 1] = points[2 * k + 1] / ih;
      }
      preview.dev.preview_pipe = saved_preview_pipe;
      status = ok ? result(error, DD_OK, "Mask geometry computed")
                  : result(error, DD_EXPORT_FAILED, "Cannot map the mask geometry through the pipe");
    }
  }
  g_free(points);
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_mask_geometry(dd_image_handle image, uint32_t grid, float *out, uint32_t out_count,
                                dd_error *error)
{
  return geometry_grid(image, NULL, 0, grid, out, out_count, error);
}

dd_status dd_host_module_geometry(dd_image_handle image, const char *operation, int32_t priority, uint32_t grid,
                                  float *out, uint32_t out_count, dd_error *error)
{
  if(!operation) return result(error, DD_INVALID_ARGUMENT, "The module geometry needs an operation");
  return geometry_grid(image, operation, priority, grid, out, out_count, error);
}

/* Desktop's preview pipe for the current history (develop.c dt_dev_process_image_job without a port): the F mipmap
 * as input with its iscale, a DT_DEV_PIXELPIPE_PREVIEW pipe on the preview develop (which mirrors the pending edits),
 * synched and dimensioned. ashift.c keeps its structure lines and its line-detection buffer in this pipe's space.
 * The caller frees it with desktop_preview_pipe_free. */
static dd_status desktop_preview_pipe(dt_dev_pixelpipe_t *pipe, dt_mipmap_buffer_t *input, dd_error *error)
{
  memset(pipe, 0, sizeof(*pipe));
  dt_mipmap_cache_get(input, active_id, DT_MIPMAP_F, DT_MIPMAP_BLOCKING, 'r');
  if(!input->buf || !input->width || !input->height)
  {
    dt_mipmap_cache_release(input);
    return result(error, DD_DECODE_FAILED, "Cannot load the preview mipmap");
  }
  if(!dt_dev_pixelpipe_init_preview(pipe))
  {
    dt_mipmap_cache_release(input);
    return result(error, DD_MEMORY_FAILED, "Cannot create the desktop preview pipe");
  }
  dt_dev_pixelpipe_set_input(pipe, &preview.dev, (float *)input->buf, input->width, input->height, input->iscale);
  dt_dev_pixelpipe_create_nodes(pipe, &preview.dev);
  dt_dev_pixelpipe_synch_all(pipe, &preview.dev);
  dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                  &pipe->processed_width, &pipe->processed_height);
  return DD_OK;
}

static void desktop_preview_pipe_free(dt_dev_pixelpipe_t *pipe, dt_mipmap_buffer_t *input)
{
  dt_dev_pixelpipe_cleanup(pipe);
  dt_mipmap_cache_release(input);
}

/* The ashift instance [priority] of the preview develop and its piece in [pipe], or NULL. */
static dt_dev_pixelpipe_iop_t *ashift_piece(dt_dev_pixelpipe_t *pipe, int32_t priority)
{
  for(GList *entry = preview.dev.iop; entry; entry = entry->next)
  {
    dt_iop_module_t *module = entry->data;
    if(!strcmp(module->op, "ashift") && module->multi_priority == priority)
      return dt_dev_distort_get_iop_pipe(&preview.dev, pipe, module);
  }
  return NULL;
}

/* Opens the preview develop and desktop's preview pipe for the ashift calls; on success [piece] is the instance. */
static dd_status ashift_begin(dd_image_handle image, int32_t priority, dt_dev_pixelpipe_t *pipe,
                              dt_mipmap_buffer_t *input, dt_dev_pixelpipe_iop_t **piece, dd_error *error)
{
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    return result(error, DD_INVALID_STATE, "Open image handle required for rotate and perspective");
  if(priority < 0) return result(error, DD_INVALID_ARGUMENT, "The ashift instance needs a priority >= 0");
  if(!preview.ready) status = create_preview(0, error);
  if(status == DD_OK) status = desktop_preview_pipe(pipe, input, error);
  if(status != DD_OK) return status;
  *piece = ashift_piece(pipe, priority);
  if(!*piece || (*piece)->buf_in.width < 1 || (*piece)->buf_in.height < 1)
  {
    desktop_preview_pipe_free(pipe, input);
    return result(error, DD_UNSUPPORTED_EDIT, "No such rotate and perspective instance in the preview pipe");
  }
  return DD_OK;
}

dd_status dd_host_ashift_points(dd_image_handle image, int32_t priority, int32_t direction, float *points,
                                uint32_t count, float dims_out[2], dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(!points || !dims_out || count > DD_ASHIFT_POINTS_MAX
     || (direction != DD_ASHIFT_TO_PARAMS && direction != DD_ASHIFT_FROM_PARAMS))
    status = result(error, DD_INVALID_ARGUMENT, "The ashift points need a direction and at most %d points",
                    DD_ASHIFT_POINTS_MAX);
  else
  {
    dt_dev_pixelpipe_t pipe;
    dt_mipmap_buffer_t input;
    dt_dev_pixelpipe_iop_t *piece = NULL;
    status = ashift_begin(image, priority, &pipe, &input, &piece, error);
    if(status == DD_OK)
    {
      /* the module's input buffer (buf_in; piece->iwidth is the pipe input), where ashift.c's lines live */
      const float iw = piece->buf_in.width, ih = piece->buf_in.height;
      dims_out[0] = iw;
      dims_out[1] = ih;
      dt_dev_pixelpipe_t *saved_preview_pipe = preview.dev.preview_pipe;
      preview.dev.preview_pipe = &pipe;
      gboolean ok;
      if(direction == DD_ASHIFT_TO_PARAMS)
      {
        /* _draw_save_lines_to_params: the lines' ends in the module's input pixels, taken back through the modules
           before it into the "original image" reference the params store */
        for(uint32_t k = 0; k < count; k++)
        {
          points[2 * k] *= iw;
          points[2 * k + 1] *= ih;
        }
        ok = dt_dev_distort_backtransform_plus(&preview.dev, &pipe, piece->module->iop_order,
                                               DT_DEV_TRANSFORM_DIR_BACK_EXCL, points, count);
      }
      else
      {
        /* _draw_retrieve_lines_from_params: the stored ends forward into the module's input, as fractions */
        ok = dt_dev_distort_transform_plus(&preview.dev, &pipe, piece->module->iop_order,
                                           DT_DEV_TRANSFORM_DIR_BACK_EXCL, points, count);
        for(uint32_t k = 0; ok && k < count; k++)
        {
          points[2 * k] /= iw;
          points[2 * k + 1] /= ih;
        }
      }
      preview.dev.preview_pipe = saved_preview_pipe;
      desktop_preview_pipe_free(&pipe, &input);
      status = ok ? result(error, DD_OK, "Rotate and perspective points mapped")
                  : result(error, DD_EXPORT_FAILED, "Cannot map the points through the pipe");
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_ashift_input(dd_image_handle image, int32_t priority, const char *output, float info_out[5],
                               dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(!output || !*output || !info_out)
    status = result(error, DD_INVALID_ARGUMENT, "The ashift input needs an output path");
  else
  {
    dt_dev_pixelpipe_t pipe;
    dt_mipmap_buffer_t input;
    dt_dev_pixelpipe_iop_t *piece = NULL;
    status = ashift_begin(image, priority, &pipe, &input, &piece, error);
    if(status == DD_OK)
    {
      /* ashift.c process() copies its preview-pipe input (roi_in of the whole image at scale 1) into g->buf for
         the line detection; here the pipe stops before the instance, so its output is that input */
      const int want_width = piece->buf_in.width, want_height = piece->buf_in.height;
      gboolean past = FALSE;
      for(GList *node = pipe.nodes; node; node = node->next)
      {
        dt_dev_pixelpipe_iop_t *p = node->data;
        if(p == piece) past = TRUE;
        if(past) p->enabled = FALSE;
      }
      dt_dev_pixelpipe_get_dimensions(&pipe, &preview.dev, pipe.iwidth, pipe.iheight,
                                      &pipe.processed_width, &pipe.processed_height);
      const int width = pipe.processed_width, height = pipe.processed_height;
      gboolean failed = width != want_width || height != want_height
                        || dt_dev_pixelpipe_process_no_gamma(&pipe, &preview.dev, 0, 0, width, height, 1.0f);
      /* a screen pipe's backbuf is an 8-bit copy; the float output stays in the cache line of the last piece that ran
         (the ones from the instance on are disabled), keyed by its hash at its position and output roi */
      const size_t data_size = sizeof(float) * 4 * (size_t)width * height;
      const float *buffer = NULL;
      dt_dev_pixelpipe_iop_t *last = NULL;
      int position = 0, index = 0;
      for(GList *node = pipe.nodes; node; node = node->next, index++)
      {
        dt_dev_pixelpipe_iop_t *p = node->data;
        if(p == piece) break;
        if(p->enabled) { last = p; position = index + 1; }
      }
      if(!failed && last && last->dsc_out.channels == 4 && last->dsc_out.datatype == TYPE_FLOAT
         && last->processed_roi_out.width == width && last->processed_roi_out.height == height)
      {
        const dt_hash_t hash = dt_dev_pixelpipe_cache_hash(&last->processed_roi_out, &pipe, position);
        if(dt_dev_pixelpipe_cache_available(&pipe, hash, data_size))
        {
          dt_iop_buffer_dsc_t local_dsc = last->dsc_out, *dsc = &local_dsc;
          void *data = NULL;
          dt_dev_pixelpipe_cache_get(&pipe, hash, data_size, &data, &dsc, NULL, FALSE);
          buffer = data;
        }
      }
      if(failed || !buffer)
        status = result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0,
                           "Cannot compute the rotate and perspective input (%dx%d for %dx%d)", width, height,
                           want_width, want_height);
      else
      {
        const uint32_t header[4] = { DD_ASHIFT_INPUT_MAGIC, DD_ASHIFT_INPUT_VERSION, (uint32_t)width, (uint32_t)height };
        gchar *contents = g_try_malloc(sizeof(header) + data_size);
        const gboolean allocated = contents != NULL;
        GError *io_error = NULL;
        gboolean written = FALSE;
        if(allocated)
        {
          memcpy(contents, header, sizeof(header));
          memcpy(contents + sizeof(header), buffer, data_size);
          written = g_file_set_contents(output, contents, (gssize)(sizeof(header) + data_size), &io_error);
        }
        g_free(contents);
        if(!written)
        {
          status = result_at(error, allocated ? DD_OUTPUT_FAILED : DD_MEMORY_FAILED, DD_STAGE_OUTPUT, 0,
                             "Cannot write the rotate and perspective input: %s",
                             io_error ? io_error->message : "out of memory");
          g_clear_error(&io_error);
        }
        else
        {
          /* width, height, offsets and scale of desktop's g->buf (buf_x_off, buf_y_off, buf_scale) */
          info_out[0] = width;
          info_out[1] = height;
          info_out[2] = 0.f;
          info_out[3] = 0.f;
          info_out[4] = 1.f;
          status = result(error, DD_OK, "Rotate and perspective input written");
        }
      }
      desktop_preview_pipe_free(&pipe, &input);
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_set_focus(dd_image_handle image, const char *operation, int32_t priority, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  const gboolean set = operation && *operation;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the module focus");
  else if(set && (priority < 0 || strlen(operation) >= sizeof(focus.operation)))
    status = result(error, DD_INVALID_ARGUMENT, "The module focus needs an operation and a priority >= 0");
  else if(set != focus.set || (set && (strcmp(operation, focus.operation) || priority != focus.priority)))
  {
    if(set && !preview.ready) status = ensure_preview(error);
    /* the skipped pieces keep their hashes (the cache hash still counts a disabled piece whose module is enabled),
       so drop the cache lines from the old and the new focus module on, like desktop's pipe rebuild on a focus change */
    const dt_iop_module_t *before = focus_module();
    int32_t order = before ? before->iop_order : INT32_MAX;
    if(status == DD_OK && set)
    {
      g_strlcpy(focus.operation, operation, sizeof(focus.operation));
      focus.priority = priority;
      focus.set = TRUE;
      const dt_iop_module_t *after = focus_module();
      if(!after)
      {
        focus.set = FALSE;
        status = result(error, DD_UNSUPPORTED_EDIT, "No such module instance in the preview pipe");
      }
      else order = MIN(order, after->iop_order);
    }
    else if(status == DD_OK)
      focus.set = FALSE;
    if(preview.ready && order != INT32_MAX)
      invalidate_preview_pipes(order, "focus: ");
    if(status == DD_OK) status = result(error, DD_OK, set ? "Module focus set" : "Module focus cleared");
  }
  else
    status = result(error, DD_OK, "Module focus unchanged");
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_focus_frame(dd_image_handle image, float *out, uint32_t out_count, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = DD_OK;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the focus frame");
  else if(!out || out_count != DD_FOCUS_FRAME_COUNT)
    status = result(error, DD_INVALID_ARGUMENT, "The focus frame needs %u floats", DD_FOCUS_FRAME_COUNT);
  else if(!preview.ready)
    status = ensure_preview(error);
  if(status == DD_OK)
  {
    /* desktop draws the crop module's frame over the whole image while a module with a cropping filter has the
       focus (darkroom.c expose, crop.c gui_post_expose "external"): the border of the normal preview, taken back to
       the pipe input with every module, then forward through the pipe the focus leaves */
    dt_dev_pixelpipe_t *pipe = &preview.pipe;
    dt_dev_pixelpipe_t *saved_preview_pipe = preview.dev.preview_pipe;
    preview.dev.preview_pipe = pipe;
    const uint32_t n = DD_FOCUS_FRAME_EDGE;
    float points[2 * DD_FOCUS_FRAME_EDGE * 4];
    dt_dev_pixelpipe_synch_all(pipe, &preview.dev);
    dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                    &pipe->processed_width, &pipe->processed_height);
    const float w0 = pipe->processed_width, h0 = pipe->processed_height;
    /* clockwise from the top left corner: top, right, bottom and left edges, [n] samples each */
    for(uint32_t e = 0; e < 4; e++)
      for(uint32_t i = 0; i < n; i++)
      {
        const float t = (float)i / (float)n;
        const float x = e == 0 ? t : e == 1 ? 1.f : e == 2 ? 1.f - t : 0.f;
        const float y = e == 0 ? 0.f : e == 1 ? t : e == 2 ? 1.f : 1.f - t;
        points[2 * (e * n + i)] = x * w0;
        points[2 * (e * n + i) + 1] = y * h0;
      }
    gboolean ok = w0 >= 1.f && h0 >= 1.f
                  && dt_dev_distort_backtransform_plus(&preview.dev, pipe, 0.0, DT_DEV_TRANSFORM_DIR_ALL, points, 4 * n);
    apply_focus_skip(pipe);
    dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                    &pipe->processed_width, &pipe->processed_height);
    const float w1 = pipe->processed_width, h1 = pipe->processed_height;
    if(ok) ok = w1 >= 1.f && h1 >= 1.f
                && dt_dev_distort_transform_plus(&preview.dev, pipe, 0.0, DT_DEV_TRANSFORM_DIR_ALL, points, 4 * n);
    for(uint32_t k = 0; ok && k < 4 * n; k++)
    {
      out[2 * k] = points[2 * k] / w1;
      out[2 * k + 1] = points[2 * k + 1] / h1;
    }
    preview.dev.preview_pipe = saved_preview_pipe;
    status = ok ? result(error, DD_OK, "Focus frame computed")
                : result(error, DD_EXPORT_FAILED, "Cannot map the focus frame through the pipe");
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_lens_defaults(dd_image_handle image, dd_lens_defaults *out, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for lens defaults");
  else if(!out)
    status = result(error, DD_INVALID_ARGUMENT, "Lens defaults output is required");
  else
  {
    dd_history_report report;
    status = fill_history_report(&report, error);
    if(status == DD_OK) status = initialize_edit_develop(&report, error);
    if(status == DD_OK)
    {
      /* the full image record, EXIF included, like _dt_dev_load_raw does */
      const dt_image_t *native_image = dt_image_cache_get(active_id, 'r');
      if(native_image)
      {
        active_develop.image_storage = *native_image;
        dt_image_cache_read_release(native_image);
      }
      dt_iop_module_t *lens = NULL;
      for(GList *entry = active_develop.iop; entry; entry = entry->next)
      {
        dt_iop_module_t *module = entry->data;
        if(!strcmp(module->op, "lens")) { lens = module; break; }
      }
      if(!lens)
        status = result(error, DD_MISSING_MODULE, "The lens module is not loaded");
      else
      {
        /* the module's reload_defaults: EXIF values plus the Lensfun database search, like the desktop */
        dt_iop_reload_defaults(lens);
        const uint8_t *params = (const uint8_t *)lens->default_params;
        uint32_t size = (uint32_t)lens->params_size;
        memset(out, 0, sizeof(*out));
        out->struct_size = sizeof(*out);
        out->modversion = (uint32_t)lens->so->version();
        out->params_size = size < sizeof(out->params) ? size : (uint32_t)sizeof(out->params);
        memcpy(out->params, params, out->params_size);
        out->found = 0;
        if(out->params_size == 356) /* lens v10 layout: method@0, camera[128]@36, lens[128]@164 */
        {
          uint32_t method = 0;
          char camera[129] = { 0 }, lens_name[129] = { 0 };
          memcpy(&method, out->params, sizeof(method));
          memcpy(camera, out->params + 36, 128);
          memcpy(lens_name, out->params + 164, 128);
          if(method == 0) /* embedded metadata: the camera itself provides the correction data */
            out->found = 1;
          else if(camera[0] && lens_name[0])
          {
            /* the Lensfun database ships next to the darktable resources: <resources>/../lensfun/version_1 */
            char *db_dir = resource_directory
              ? g_build_filename(resource_directory, "..", "lensfun", "version_1", NULL) : NULL;
            int match = db_dir ? dd_lensfun_db_match(db_dir, camera, lens_name) : -1;
            g_free(db_dir);
            if(match < 0)
              status = result(error, DD_MISSING_RESOURCE, "The Lensfun database could not be queried");
            else
              out->found = (uint32_t)match;
          }
        }
        if(status == DD_OK)
          status = result(error, DD_OK, "Lens defaults computed");
      }
    }
  }
  G_UNLOCK(engine);
  return status;
}

static void free_preview(void)
{
  if(!preview.ready) return;
  if(detail.ready)
  {
    dt_dev_pixelpipe_cleanup(&detail.pipe);
    detail.ready = FALSE;
  }
  dt_dev_pixelpipe_cleanup(&preview.pipe);
  dt_dev_cleanup(&preview.dev);
  dt_mipmap_cache_release(&preview.input);
  preview.ready = FALSE;
}

/* Applies an edit that the native history accepted to the preview develop the way the darkroom does (module params,
 * then a history item), so the next render only recomputes the changed module and the ones after it. If the preview
 * history does not change like the native one, the preview is dropped and rebuilt from the library on next use.
 * A mask edit ([blend] non-NULL, [has_forms] with the new form set already in active_develop) is mirrored the same
 * way, like the darkroom's mask manager: the preview keeps its loaded image and upstream cache lines. */
static void mirror_preview_edit(const char *operation, int32_t instance_priority, const uint8_t *params,
                                uint32_t params_size, gboolean new_instance, gboolean enabled, uint32_t grows,
                                const char *label, const dt_develop_blend_params_t *blend, gboolean has_forms)
{
  if(!preview.ready) return;
  dt_iop_module_t *module = NULL;
  for(GList *entry = preview.dev.iop; entry; entry = entry->next)
  {
    dt_iop_module_t *candidate = entry->data;
    if(!strcmp(candidate->op, operation) && candidate->multi_priority == instance_priority)
    {
      module = candidate;
      break;
    }
  }
  const gboolean blending = module && (module->flags() & IOP_FLAGS_SUPPORTS_BLENDING);
  if(!module || module->params_size != (int32_t)params_size || ((blend || has_forms) && !blending))
  {
    free_preview();
    return;
  }
  const guint count = g_list_length(preview.dev.history);
  const int end = preview.dev.history_end;
  const gboolean previous_focus_hash = preview.dev.focus_hash;
  const dt_dev_history_item_t *last_item = g_list_last(preview.dev.history)
                                            ? g_list_last(preview.dev.history)->data : NULL;
  memcpy(module->params, params, params_size);
  if(!new_instance) module->enabled = enabled;
  if(label)
  {
    g_strlcpy(module->multi_name, label, sizeof(module->multi_name));
    module->multi_name_hand_edited = label[0] ? TRUE : FALSE;
  }
  if(blend)
  {
    dt_develop_blend_params_t copy;
    memcpy(&copy, blend, sizeof(copy));
    dt_iop_commit_blend_params(module, &copy);
  }
  else if(blending)
  {
    /* preview.dev modules keep their defaults (dt_dev_load_image does not pop the history), and the new history
       item snapshots module->blend_params: take the instance's blend from its last active history item */
    int index = 0;
    const dt_dev_history_item_t *own = NULL;
    for(GList *entry = preview.dev.history; entry && index < preview.dev.history_end; entry = entry->next, index++)
    {
      const dt_dev_history_item_t *item = entry->data;
      if(item->module == module && item->blend_params) own = item;
    }
    if(own) memcpy(module->blend_params, own->blend_params, sizeof(dt_develop_blend_params_t));
  }
  if(has_forms)
  {
    g_list_free_full(preview.dev.forms, (GDestroyNotify)dt_masks_free_form);
    preview.dev.forms = dt_masks_dup_forms_deep(active_develop.forms, NULL);
  }
  if(last_item) preview.dev.focus_hash = !last_item->focus_hash;
  if(has_forms)
    dt_dev_add_masks_history_item_ext(&preview.dev, module, new_instance ? TRUE : enabled, TRUE);
  else
    dt_dev_add_history_item_ext(&preview.dev, module, new_instance ? TRUE : enabled, TRUE);
  preview.dev.focus_hash = previous_focus_hash;
  if(g_list_length(preview.dev.history) != count + grows || preview.dev.history_end != end + (int)grows)
  {
    free_preview();
    return;
  }
  if(blend || has_forms)
  {
    /* The piece hash only covers drawn forms through darktable.develop (imageop.c dt_iop_commit_params), which is
       not this develop headless, so a moved shape keeps the hash: invalidate like the GUI's refresh, from the
       first module whose output depends on the edited mask or form set */
    int32_t order = module->iop_order;
    if(has_forms)
      for(GList *node = preview.pipe.nodes; node; node = node->next)
      {
        const dt_dev_pixelpipe_iop_t *piece = node->data;
        const dt_develop_blend_params_t *bp = piece->blendop_data;
        const gboolean uses_forms = (bp && bp->mask_id != NO_MASKID)
                                    || (piece->module->flags() & IOP_FLAGS_NO_MASKS);
        if(piece->enabled && uses_forms && piece->module->iop_order < order) order = piece->module->iop_order;
      }
    invalidate_preview_pipes(order, "mask edit: ");
  }
}

/* ---- mask edit wire format (Roadmap_mask.md M1/M2; same layout as Masks.encodeForms in Kotlin and
 * encode_mask_forms in tools/compare_xmp_semantics.py), all integers little-endian -------------- */
#define DD_MASK_TLV_VERSION 1
#define DD_MASK_TLV_MAX_FORMS 1024
#define DD_MASK_TLV_MAX_BYTES (1024u * 1024u)
/* the shape bits of dt_masks_type_t (CLONE/NON_CLONE flag bits stripped) */
#define DD_MASK_SHAPE_MASK 0x77

static int mask_point_struct_size(int32_t type)
{
  switch(type & DD_MASK_SHAPE_MASK)
  {
    case DT_MASKS_CIRCLE: return (int)sizeof(dt_masks_point_circle_t);
    case DT_MASKS_PATH: return (int)sizeof(dt_masks_point_path_t);
    case DT_MASKS_GROUP: return (int)sizeof(dt_masks_point_group_t);
    case DT_MASKS_GRADIENT: return (int)sizeof(dt_masks_point_gradient_t);
    case DT_MASKS_ELLIPSE: return (int)sizeof(dt_masks_point_ellipse_t);
    case DT_MASKS_BRUSH: return (int)sizeof(dt_masks_point_brush_t);
    default: return 0;
  }
}

static uint32_t le32(const uint8_t *p)
{
  return (uint32_t)p[0] | ((uint32_t)p[1] << 8) | ((uint32_t)p[2] << 16) | ((uint32_t)p[3] << 24);
}

/* Parses the mask form list TLV into a newly allocated GList of dt_masks_form_t (formid/name/version/
 * source/points filled in, points as raw structs). The list is the complete resulting form set.
 * Fails closed on any malformed input; [out] is NULL on failure. */
static dd_status parse_mask_forms(const uint8_t *tlv, uint32_t size, GList **out, dd_error *error)
{
  *out = NULL;
  if(size < 8 || size > DD_MASK_TLV_MAX_BYTES)
    return result(error, DD_INVALID_ARGUMENT, "Invalid mask forms TLV size");
  if(le32(tlv) != DD_MASK_TLV_VERSION)
    return result(error, DD_INVALID_ARGUMENT, "Unsupported mask forms TLV version");
  const uint32_t count = le32(tlv + 4);
  if(count > DD_MASK_TLV_MAX_FORMS)
    return result(error, DD_INVALID_ARGUMENT, "Invalid mask forms count");
  GList *forms = NULL;
  uint32_t pos = 8;
  dd_status status = DD_OK;
  for(uint32_t i = 0; i < count && status == DD_OK; i++)
  {
    if(pos + 152 > size) { status = result(error, DD_INVALID_ARGUMENT, "Truncated mask form header"); break; }
    const int32_t formid = (int32_t)le32(tlv + pos);
    const int32_t type = (int32_t)le32(tlv + pos + 4);
    const int32_t version = (int32_t)le32(tlv + pos + 136);
    float source[2];
    memcpy(source, tlv + pos + 140, 8); /* host is little-endian, like the wire format */
    const int32_t nb = (int32_t)le32(tlv + pos + 148);
    const int point_size = mask_point_struct_size(type);
    if(formid <= 0 || point_size <= 0 || version != DEVELOP_MASKS_VERSION || nb < 0
       || (uint64_t)nb * (uint64_t)point_size > (uint64_t)(size - pos - 152))
    {
      status = result(error, DD_INVALID_ARGUMENT, "Invalid mask form in TLV");
      break;
    }
    for(GList *existing = forms; existing; existing = existing->next)
      if(((dt_masks_form_t *)existing->data)->formid == formid)
      {
        status = result(error, DD_INVALID_ARGUMENT, "Duplicate mask form id in TLV");
        break;
      }
    if(status != DD_OK) break;
    /* the TLV is the complete resulting form set, so ids may repeat ones already in dev->forms */
    dt_masks_form_t *form = dt_masks_create((dt_masks_type_t)type);
    if(!form) { status = result(error, DD_MEMORY_FAILED, "Cannot create mask form"); break; }
    form->formid = formid;
    form->version = version;
    g_strlcpy(form->name, (const char *)tlv + pos + 8, sizeof(form->name));
    memcpy(form->source, source, sizeof(form->source));
    const uint8_t *points = tlv + pos + 152;
    for(int32_t p = 0; p < nb; p++)
    {
      void *point = g_malloc(point_size);
      memcpy(point, points + (size_t)p * point_size, point_size);
      form->points = g_list_append(form->points, point);
    }
    forms = g_list_append(forms, form);
    pos += 152 + (uint32_t)nb * (uint32_t)point_size;
  }
  if(status == DD_OK && pos != size)
    status = result(error, DD_INVALID_ARGUMENT, "Trailing bytes in mask forms TLV");
  if(status != DD_OK)
  {
    g_list_free_full(forms, (GDestroyNotify)dt_masks_free_form);
    return status;
  }
  *out = forms;
  return DD_OK;
}

/* Serializes a form's points exactly like dt_masks_write_masks_history_item does (raw point structs). */
static uint8_t *form_points_blob(const dt_masks_form_t *form, uint32_t *out_len)
{
  const size_t point_size = form->functions ? form->functions->point_struct_size : 0;
  const guint nb = g_list_length(form->points);
  uint8_t *blob = g_malloc(nb * point_size ? nb * point_size : 1);
  size_t pos = 0;
  for(GList *p = form->points; p; p = p->next)
  {
    memcpy(blob + pos, p->data, point_size);
    pos += point_size;
  }
  *out_len = (uint32_t)pos;
  return blob;
}

static gboolean form_equal(const dt_masks_form_t *a, const dt_masks_form_t *b)
{
  if(a->formid != b->formid || a->type != b->type || a->version != b->version
     || strcmp(a->name, b->name) || memcmp(a->source, b->source, sizeof(a->source))
     || g_list_length(a->points) != g_list_length(b->points))
    return FALSE;
  uint32_t la = 0, lb = 0;
  uint8_t *ba = form_points_blob(a, &la), *bb = form_points_blob(b, &lb);
  const gboolean equal = la == lb && !memcmp(ba, bb, la);
  g_free(ba);
  g_free(bb);
  return equal;
}

static gboolean forms_equal(GList *a, GList *b)
{
  if(g_list_length(a) != g_list_length(b)) return FALSE;
  for(GList *ea = a, *eb = b; ea && eb; ea = ea->next, eb = eb->next)
    if(!form_equal(ea->data, eb->data)) return FALSE;
  return TRUE;
}

/* Appends the expected masks_history rows of a mask edit to the in-memory expected sidecar (the one
 * dd_host_write_sidecar compares the native candidate against): one row per TLV form, all with
 * [num]. Blob properties are encoded like the native writer does; the semantic model decodes them. */
static dd_status expect_mask_rows(const uint8_t *forms_tlv, uint32_t forms_size, int num, dd_error *error)
{
  GList *forms = NULL;
  dd_status status = parse_mask_forms(forms_tlv, forms_size, &forms, error);
  if(status != DD_OK) return status;
  xmlNode *description = expected_description();
  xmlNs *dt = xmlSearchNsByHref(expected_sidecar, description, DT_NS);
  xmlNs *rdf = xmlSearchNsByHref(expected_sidecar, description, RDF_NS);
  xmlNode *masks = NULL, *seq = NULL;
  for(xmlNode *child = description->children; child; child = child->next)
    if(child->type == XML_ELEMENT_NODE && child->ns && !xmlStrcmp(child->ns->href, DT_NS)
       && !xmlStrcmp(child->name, BAD_CAST "masks_history"))
      masks = child;
  if(!masks)
  {
    masks = xmlNewChild(description, NULL, BAD_CAST "masks_history", NULL);
    masks->ns = dt;
  }
  for(xmlNode *child = masks->children; child; child = child->next)
    if(child->type == XML_ELEMENT_NODE && child->ns && !xmlStrcmp(child->ns->href, RDF_NS)
       && !xmlStrcmp(child->name, BAD_CAST "Seq"))
      seq = child;
  if(!seq)
  {
    seq = xmlNewChild(masks, NULL, BAD_CAST "Seq", NULL);
    seq->ns = rdf;
  }
  char text[64];
  for(GList *entry = forms; entry && status == DD_OK; entry = entry->next)
  {
    dt_masks_form_t *form = entry->data;
    xmlNode *li = xmlNewChild(seq, NULL, BAD_CAST "li", NULL);
    li->ns = rdf;
    snprintf(text, sizeof(text), "%d", num);
    xmlSetNsProp(li, dt, BAD_CAST "mask_num", BAD_CAST text);
    snprintf(text, sizeof(text), "%d", form->formid);
    xmlSetNsProp(li, dt, BAD_CAST "mask_id", BAD_CAST text);
    snprintf(text, sizeof(text), "%d", (int)form->type);
    xmlSetNsProp(li, dt, BAD_CAST "mask_type", BAD_CAST text);
    xmlSetNsProp(li, dt, BAD_CAST "mask_name", BAD_CAST form->name);
    snprintf(text, sizeof(text), "%d", form->version);
    xmlSetNsProp(li, dt, BAD_CAST "mask_version", BAD_CAST text);
    uint32_t blob_len = 0;
    uint8_t *blob = form_points_blob(form, &blob_len);
    char *encoded = dt_exif_xmp_encode(blob, (int)blob_len, NULL);
    xmlSetNsProp(li, dt, BAD_CAST "mask_points", BAD_CAST encoded);
    free(encoded);
    g_free(blob);
    snprintf(text, sizeof(text), "%u", (unsigned)g_list_length(form->points));
    xmlSetNsProp(li, dt, BAD_CAST "mask_nb", BAD_CAST text);
    char *src = dt_exif_xmp_encode((const unsigned char *)form->source, (int)sizeof(form->source), NULL);
    xmlSetNsProp(li, dt, BAD_CAST "mask_src", BAD_CAST src);
    free(src);
  }
  g_list_free_full(forms, (GDestroyNotify)dt_masks_free_form);
  return status;
}

/* Read-back check after dt_dev_write_history_ext: the DB rows the XMP writer will serialize must be
 * exactly the requested mask edit — the history item carries the blend blob, and masks_history holds one
 * row per TLV form with the item's num. Fail closed on any difference. */
static dd_status verify_mask_edit(gboolean merged, int item_num, const uint8_t *blend,
                                  const uint8_t *forms_tlv, uint32_t forms_size, dd_error *error)
{
  (void)merged;
  dd_status status = DD_OK;
  if(blend)
  {
    sqlite3_stmt *row = NULL;
    if(sqlite3_prepare_v2(dt_database_get(darktable.db),
        "SELECT blendop_params, blendop_version FROM main.history WHERE imgid=?1 AND num=?2",
        -1, &row, NULL) != SQLITE_OK
       || sqlite3_bind_int(row, 1, active_id) != SQLITE_OK
       || sqlite3_bind_int(row, 2, item_num) != SQLITE_OK
       || sqlite3_step(row) != SQLITE_ROW
       || sqlite3_column_bytes(row, 0) != (int)sizeof(dt_develop_blend_params_t)
       || memcmp(sqlite3_column_blob(row, 0), blend, sizeof(dt_develop_blend_params_t))
       || sqlite3_column_int(row, 1) != DEVELOP_BLEND_VERSION)
    {
      status = result(error, DD_UNSUPPORTED_EDIT, "Native history item does not carry the requested blend params");
    }
    sqlite3_finalize(row);
  }
  if(status == DD_OK && forms_tlv)
  {
    GList *forms = NULL;
    status = parse_mask_forms(forms_tlv, forms_size, &forms, error);
    if(status == DD_OK)
    {
      sqlite3_stmt *count_row = NULL;
      if(sqlite3_prepare_v2(dt_database_get(darktable.db),
          "SELECT count(*) FROM main.masks_history WHERE imgid=?1 AND num=?2", -1, &count_row, NULL) != SQLITE_OK
         || sqlite3_bind_int(count_row, 1, active_id) != SQLITE_OK
         || sqlite3_bind_int(count_row, 2, item_num) != SQLITE_OK
         || sqlite3_step(count_row) != SQLITE_ROW
         || sqlite3_column_int(count_row, 0) != (int)g_list_length(forms))
        status = result(error, DD_UNSUPPORTED_EDIT, "Native masks_history row count differs from the request");
      sqlite3_finalize(count_row);
      for(GList *entry = forms; status == DD_OK && entry; entry = entry->next)
      {
        const dt_masks_form_t *form = entry->data;
        sqlite3_stmt *row = NULL;
        uint32_t blob_len = 0;
        uint8_t *blob = form_points_blob(form, &blob_len);
        if(sqlite3_prepare_v2(dt_database_get(darktable.db),
            "SELECT form, name, version, points, points_count, source FROM main.masks_history"
            " WHERE imgid=?1 AND num=?2 AND formid=?3", -1, &row, NULL) != SQLITE_OK
           || sqlite3_bind_int(row, 1, active_id) != SQLITE_OK
           || sqlite3_bind_int(row, 2, item_num) != SQLITE_OK
           || sqlite3_bind_int(row, 3, form->formid) != SQLITE_OK
           || sqlite3_step(row) != SQLITE_ROW
           || sqlite3_column_int(row, 0) != (int)form->type
           || strcmp((const char *)sqlite3_column_text(row, 1), form->name)
           || sqlite3_column_int(row, 2) != form->version
           || sqlite3_column_bytes(row, 3) != (int)blob_len
           || memcmp(sqlite3_column_blob(row, 3), blob, blob_len)
           || sqlite3_column_int(row, 4) != (int)g_list_length(form->points)
           || sqlite3_column_bytes(row, 5) != (int)sizeof(form->source)
           || memcmp(sqlite3_column_blob(row, 5), form->source, sizeof(form->source)))
          status = result(error, DD_UNSUPPORTED_EDIT, "Native masks_history row differs from the request");
        sqlite3_finalize(row);
        g_free(blob);
      }
      g_list_free_full(forms, (GDestroyNotify)dt_masks_free_form);
    }
  }
  return status;
}

/* enabled_request: -1 keeps the instance's enabled state, 0 and 1 switch it off or on with the edit.
 * label: NULL keeps the instance's multi_name, otherwise it becomes the instance label (multi_name_hand_edited
 * set when non-empty), like darktable's rename action.
 * blend/forms_tlv: the mask edit payload of dd_host_set_module_mask (both NULL for plain edits). */
static dd_status set_module_state(dd_image_handle image, const char *operation, int32_t instance_priority,
                                  const uint8_t *params, uint32_t params_size, int enabled_request,
                                  const char *label, const uint8_t *blend, uint32_t blend_size,
                                  const uint8_t *forms_tlv, uint32_t forms_size, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for module edits");
  else if(!supported_edit_operation(operation) || instance_priority < 0 || !params || !params_size)
    status = result(error, DD_INVALID_ARGUMENT, "Only exposure/local-contrast/sharpen/white-balance/color-calibration native params are accepted");
  else
  {
    dd_history_report report;
    status = fill_history_report(&report, error);
    if(status == DD_OK) status = initialize_edit_develop(&report, error);
    if(status == DD_OK) status = fill_history_report(&report, error);
    dt_iop_module_t *module = NULL;
    if(status == DD_OK && report.history_count != report.history_end)
      status = result(error, DD_UNSUPPORTED_EDIT,
                      "Cannot edit while undone history entries are present; preserving redo history is unsupported");
    for(GList *entry = active_develop.iop; status == DD_OK && entry; entry = entry->next)
    {
      dt_iop_module_t *candidate = entry->data;
      if(!strcmp(candidate->op, operation) && candidate->multi_priority == instance_priority)
      {
        module = candidate;
        break;
      }
    }
    gboolean duplicated = FALSE;
    if(status == DD_OK && !module)
    {
      /* A further instance of a module that already has one in the pipe (darktable's "multiple instances"
       * action): duplicate the lowest-priority instance like dt_iop_gui_duplicate does, move it to the
       * requested priority, and copy its blend state. The params come from the request below. */
      dt_iop_module_t *base = NULL;
      for(GList *entry = active_develop.iop; entry; entry = entry->next)
      {
        dt_iop_module_t *candidate = entry->data;
        if(!strcmp(candidate->op, operation) && (!base || candidate->multi_priority < base->multi_priority))
          base = candidate;
      }
      if(!base || instance_priority <= 0)
        status = result(error, DD_UNSUPPORTED_EDIT, "Requested module instance is unavailable");
      else
      {
        module = dt_dev_module_duplicate(&active_develop, base);
        if(!module)
          status = result(error, DD_MEMORY_FAILED, "Cannot duplicate the module instance");
        else
        {
          if(module->multi_priority != instance_priority)
            dt_iop_update_multi_priority(module, instance_priority);
          if(module->flags() & IOP_FLAGS_SUPPORTS_BLENDING)
            dt_iop_commit_blend_params(module, base->blend_params);
          g_strlcpy(module->multi_name, label ? label : "", sizeof(module->multi_name));
          module->multi_name_hand_edited = label && label[0] ? TRUE : FALSE;
          duplicated = TRUE;
        }
      }
    }
    if(status == DD_OK && module && params_size != module->params_size)
      status = result(error, DD_INVALID_ARGUMENT, "Native parameter size does not match the current module version");

    /* the mask edit payload: blend replaces the module's blend params, forms_tlv the image's whole form set */
    GList *mask_forms = NULL;
    dt_develop_blend_params_t new_blend;
    memset(&new_blend, 0, sizeof(new_blend));
    const gboolean has_blend = blend != NULL;
    const gboolean has_forms = forms_tlv != NULL && forms_size > 0;
    if(status == DD_OK && has_forms && !has_blend)
      status = result(error, DD_INVALID_ARGUMENT, "Mask forms require blend params");
    if(status == DD_OK && has_blend && module)
    {
      if(blend_size != sizeof(dt_develop_blend_params_t))
        status = result(error, DD_INVALID_ARGUMENT, "Blend params must be 420 bytes at the pinned blend version");
      else if(!(module->flags() & IOP_FLAGS_SUPPORTS_BLENDING))
        status = result(error, DD_UNSUPPORTED_EDIT, "This module does not support blending or masks");
      else
      {
        memcpy(&new_blend, blend, sizeof(new_blend));
        if(new_blend.blend_cst == DEVELOP_BLEND_CS_NONE)
          status = result(error, DD_INVALID_ARGUMENT, "Blend colorspace must not be none");
      }
    }
    if(status == DD_OK && has_forms)
      status = parse_mask_forms(forms_tlv, forms_size, &mask_forms, error);
    if(status == DD_OK && has_blend && has_forms)
    {
      /* the drawn group the blend points at must be in the new form list; clearing all forms requires mask_id 0 */
      if(g_list_length(mask_forms) == 0 && new_blend.mask_id != NO_MASKID)
        status = result(error, DD_INVALID_ARGUMENT, "Clearing all forms requires mask_id 0");
      else if(new_blend.mask_id != NO_MASKID)
      {
        gboolean found = FALSE;
        for(GList *e = mask_forms; e; e = e->next)
        {
          const dt_masks_form_t *f = e->data;
          if(f->formid == new_blend.mask_id && (f->type & DT_MASKS_GROUP)) found = TRUE;
        }
        if(!found)
          status = result(error, DD_INVALID_ARGUMENT, "Drawn mask requires its group form in the form list");
      }
    }
    if(status != DD_OK && mask_forms)
    {
      g_list_free_full(mask_forms, (GDestroyNotify)dt_masks_free_form);
      mask_forms = NULL;
    }

    gboolean active_instance = FALSE, new_instance = FALSE;
    if(status == DD_OK)
    {
      int index = 0;
      for(GList *entry = active_develop.history; entry && index < active_develop.history_end;
          entry = entry->next, ++index)
      {
        const dt_dev_history_item_t *item = entry->data;
        if(item->module == module && item->multi_priority == instance_priority)
          active_instance = TRUE;
      }
      if(!active_instance)
      {
        /* The base instance of a module that is not in the history yet (for example local contrast or sharpen
         * on an image with the default history) is switched on by its first edit, like in the darkroom. Further
         * instances are not supported. In a custom module order the sidecar's order list must already hold the
         * module's base entry (darktable lists every module there), which gives it its place. */
        if(module->multi_priority == 0 && module->iop_order > 0 && module->iop_order < INT_MAX)
          new_instance = TRUE;
        else if(duplicated)
          new_instance = TRUE;
        else
          status = result(error, DD_UNSUPPORTED_EDIT, "Requested module instance is not in active history");
      }
    }

    if(status == DD_OK && new_instance && enabled_request == 0)
      status = result(error, DD_INVALID_ARGUMENT, "A module that is not in the history cannot be switched off");
    if(status == DD_OK && label && strlen(label) >= sizeof(module->multi_name))
      status = result(error, DD_INVALID_ARGUMENT, "Instance label is too long");
    const gboolean previous_enabled = module ? module->enabled : FALSE;
    const gboolean want_enabled = enabled_request < 0 ? previous_enabled : enabled_request != 0;
    if(status == DD_OK && !memcmp(module->params, params, params_size)
       && (new_instance ? module->enabled : want_enabled == previous_enabled)
       && (!label || !g_strcmp0(module->multi_name, label))
       && (!has_blend || !memcmp(module->blend_params, blend, blend_size))
       && (!has_forms || forms_equal(active_develop.forms, mask_forms)))
      status = result(error, DD_NO_CHANGES, "Module parameters, state, label and mask are unchanged");

    if(status == DD_OK)
    {
      uint8_t *previous_params = g_memdup2(module->params, params_size);
      dt_develop_blend_params_t previous_blend;
      memcpy(&previous_blend, module->blend_params, sizeof(previous_blend));
      GList *previous_forms = has_forms ? dt_masks_dup_forms_deep(active_develop.forms, NULL) : NULL;
      const gboolean previous_focus_hash = active_develop.focus_hash;
      const dt_dev_history_item_t *last_item = g_list_last(active_develop.history)
                                                ? g_list_last(active_develop.history)->data : NULL;
      /* The params equal to the last history item of the same instance: darktable changes that item in place.
       * A drawn-mask edit never merges: include_masks forces a new item that snapshots the form set. */
      const gboolean merged = !has_forms && !new_instance && last_item && last_item->module == module
                              && last_item->multi_priority == instance_priority && last_item->params
                              && !memcmp(last_item->params, params, params_size);
      memcpy(module->params, params, params_size);
      if(!new_instance) module->enabled = want_enabled;
      if(label)
      {
        g_strlcpy(module->multi_name, label, sizeof(module->multi_name));
        module->multi_name_hand_edited = label[0] ? TRUE : FALSE;
      }
      if(has_blend)
      {
        memcpy(module->blend_params, blend, sizeof(dt_develop_blend_params_t));
        dt_iop_commit_blend_params(module, module->blend_params);
      }
      if(has_forms)
      {
        g_list_free_full(active_develop.forms, (GDestroyNotify)dt_masks_free_form);
        active_develop.forms = mask_forms;
        mask_forms = NULL; /* ownership moved to the develop */
      }
      if(last_item) active_develop.focus_hash = !last_item->focus_hash;
      /* with drawn forms the history item must snapshot the form set (include_masks), like the mask manager;
       * no_image=TRUE: the engine's develop has no gui pipes, and no_image=FALSE would dereference them */
      if(has_forms)
        dt_dev_add_masks_history_item_ext(&active_develop, module, new_instance ? TRUE : want_enabled, TRUE);
      else
        dt_dev_add_history_item_ext(&active_develop, module, new_instance ? TRUE : want_enabled, TRUE);
      active_develop.focus_hash = previous_focus_hash;

      const uint32_t grows = merged ? 0 : 1;
      /* hist->num is only set for items read from the database, so a merged (in-place) item is addressed by
       * its list index: the last item, history_end == history_count here. */
      const int item_num = merged ? (int)report.history_count - 1 : (int)report.history_count;
      if(active_develop.history_end != report.history_end + grows
         || g_list_length(active_develop.history) != report.history_count + grows)
      {
        memcpy(module->params, previous_params, params_size);
        module->enabled = previous_enabled;
        if(has_blend) memcpy(module->blend_params, &previous_blend, sizeof(previous_blend));
        if(has_forms)
        {
          g_list_free_full(active_develop.forms, (GDestroyNotify)dt_masks_free_form);
          active_develop.forms = previous_forms;
          previous_forms = NULL;
        }
        status = result(error, DD_UNSUPPORTED_EDIT, "Native engine did not append a history item");
      }
      else
      {
        dt_database_start_transaction(darktable.db);
        dt_dev_write_history_ext(&active_develop, active_id);
        dt_database_release_transaction(darktable.db);
        status = expect_module_edit(module, new_instance, merged, new_instance ? TRUE : want_enabled,
                                    has_blend ? blend : NULL, has_forms ? forms_tlv : NULL,
                                    has_forms ? forms_size : 0, error);
        if(status == DD_OK)
          status = verify_mask_edit(merged, item_num, has_blend ? blend : NULL,
                                    has_forms ? forms_tlv : NULL, has_forms ? forms_size : 0, error);
        if(status == DD_OK)
        {
          mirror_preview_edit(operation, instance_priority, params, params_size, new_instance, want_enabled, grows,
                              label, has_blend ? &new_blend : NULL, has_forms);
          status = result(error, DD_OK, "Appended native module history");
        }
        else
        {
          free_preview();
          if(has_forms && active_develop.forms)
          {
            g_list_free_full(active_develop.forms, (GDestroyNotify)dt_masks_free_form);
            active_develop.forms = previous_forms;
            previous_forms = NULL;
          }
        }
      }
      g_free(previous_params);
      if(previous_forms) g_list_free_full(previous_forms, (GDestroyNotify)dt_masks_free_form);
      if(mask_forms) g_list_free_full(mask_forms, (GDestroyNotify)dt_masks_free_form);
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_set_module_params(dd_image_handle image, const char *operation,
                                    int32_t instance_priority, const uint8_t *params,
                                    uint32_t params_size, const char *label, dd_error *error)
{
  return set_module_state(image, operation, instance_priority, params, params_size, -1, label, NULL, 0, NULL, 0, error);
}

dd_status dd_host_set_module_state(dd_image_handle image, const char *operation,
                                   int32_t instance_priority, const uint8_t *params,
                                   uint32_t params_size, int32_t enabled, const char *label, dd_error *error)
{
  return set_module_state(image, operation, instance_priority, params, params_size, enabled ? 1 : 0, label, NULL, 0, NULL, 0, error);
}

dd_status dd_host_set_module_mask(dd_image_handle image, const char *operation,
                                  int32_t instance_priority, const uint8_t *params,
                                  uint32_t params_size, int32_t enabled, const char *label,
                                  const uint8_t *blend, uint32_t blend_size,
                                  const uint8_t *forms_tlv, uint32_t forms_size, dd_error *error)
{
  return set_module_state(image, operation, instance_priority, params, params_size, enabled ? 1 : 0, label,
                          blend, blend_size, forms_tlv, forms_size, error);
}

/* Locates a difference of two semantic models in the log (tag DroidtableNative on Android). The models
 * contain metadata values, so only the offset and sizes are logged. */
static void log_model_difference(const char *expected, const char *actual)
{
  size_t at = 0;
  while(expected[at] && expected[at] == actual[at]) at++;
  g_message("droidtable: sidecar semantic models differ at offset %zu (expected %zu bytes, candidate %zu bytes)", at,
            strlen(expected), strlen(actual));
}

#define XMPMM_NS BAD_CAST "http://ns.adobe.com/xap/1.0/mm/"

/* darktable writes xmpMM:DerivedFrom from the file name of the RAW it was handed. The sidecar of a
 * desktop keeps the desktop's file name, the engine may see the same file under another name, and a
 * renamed RAW is rewritten by desktop darktable as well. So the one expected difference to the opened
 * sidecar is this property taking the name of the opened RAW. It is never added when absent. */
static void align_derived_from(void)
{
  xmlNode *description = expected_description();
  if(!description || !active_raw_path) return;
  char *name = g_path_get_basename(active_raw_path);
  if(xmlHasNsProp(description, BAD_CAST "DerivedFrom", XMPMM_NS))
  {
    xmlNs *ns = xmlSearchNsByHref(expected_sidecar, description, XMPMM_NS);
    if(ns) xmlSetNsProp(description, ns, BAD_CAST "DerivedFrom", BAD_CAST name);
  }
  for(xmlNode *child = description->children; child; child = child->next)
    if(child->type == XML_ELEMENT_NODE && child->ns && !xmlStrcmp(child->name, BAD_CAST "DerivedFrom")
       && !xmlStrcmp(child->ns->href, XMPMM_NS))
      xmlNodeSetContent(child, BAD_CAST name);
  g_free(name);
}

dd_status dd_host_write_sidecar(dd_image_handle image, const char *staging_path, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !active_id || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for sidecar write");
  else if(!absolute_path(staging_path))
    status = result(error, DD_INVALID_ARGUMENT, "Staging path must be absolute");
  else if(same_canonical_path(staging_path, active_raw_path)
          || same_canonical_path(staging_path, active_sidecar_path))
    status = result(error, DD_INVALID_ARGUMENT, "Staging path must not be the RAW or imported sidecar");
  else if(g_file_test(staging_path, G_FILE_TEST_EXISTS))
    status = result(error, DD_OUTPUT_FAILED, "Staging path already exists");
  else if((status = restore_sidecar_provenance(error)) != DD_OK)
  {
    /* No candidate can be trusted without the opened provenance. */
  }
  else
  {
    char *candidate = g_build_filename(candidate_directory, "sidecar-XXXXXX", NULL);
    int fd = g_mkstemp(candidate);
    GError *io_error = NULL;
    if(fd < 0)
      status = result(error, DD_OUTPUT_FAILED, "Cannot create engine-private XMP candidate");
    else if(!g_close(fd, &io_error)
            || !g_file_set_contents(candidate, opened_sidecar_bytes, opened_sidecar_size, &io_error))
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                         "Cannot seed private candidate from the opened XMP: %s",
                         io_error ? io_error->message : "unknown I/O error");
    else if(dt_exif_xmp_write(active_id, candidate, FALSE))
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0, "Native darktable XMP writer failed");
    else
    {
      GStatBuf file_info;
      if(g_stat(candidate, &file_info) || !S_ISREG(file_info.st_mode) || file_info.st_size <= 0)
        status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                           "Native writer did not produce a nonempty regular sidecar");
      else
        status = validate_history(candidate, active_id, error);
      if(status == DD_OK)
      {
        xmlDoc *document = xmlReadFile(candidate, NULL, XML_PARSE_NONET);
        align_derived_from();
        char *expected = dd_xmp_semantic_model(expected_sidecar);
        char *actual = dd_xmp_semantic_model(document);
        if(expected && actual && strcmp(expected, actual)) log_model_difference(expected, actual);
        if(!expected || !actual || strcmp(expected, actual))
          status = result(error, DD_UNSUPPORTED_HISTORY,
                          "Native candidate changes unapproved XMP state; staging output refused");
        g_free(expected);
        g_free(actual);
        xmlFreeDoc(document);
      }
      if(status == DD_OK)
      {
        GFile *source = g_file_new_for_path(candidate);
        GFile *destination = g_file_new_for_path(staging_path);
        if(!g_file_move(source, destination, G_FILE_COPY_NONE, NULL, NULL, NULL, &io_error))
          status = result(error, DD_OUTPUT_FAILED, "Cannot deliver validated XMP candidate: %s",
                          io_error ? io_error->message : "unknown I/O error");
        else status = result(error, DD_OK, "Native sidecar matches expected edits and preserved state");
        g_object_unref(source);
        g_object_unref(destination);
      }
    }
    g_clear_error(&io_error);
    if(fd >= 0 && g_file_test(candidate, G_FILE_TEST_EXISTS) && g_unlink(candidate))
    {
      int saved_errno = errno;
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                         "Cannot remove private XMP candidate %s: %s", candidate, g_strerror(saved_errno));
    }
    g_free(candidate);
  }
  G_UNLOCK(engine);
  return status;
}

/* Maps a failed export or preview to the image's load status, so decoder errors keep their own codes. */
static dd_status render_failure(dd_error *error)
{
  const dt_image_t *native_image = dt_image_cache_get(active_id, 'r');
  dt_imageio_retval_t load_status = native_image ? native_image->load_status : DT_IMAGEIO_OK;
  if(native_image) dt_image_cache_read_release(native_image);
  switch(load_status)
  {
    case DT_IMAGEIO_FILE_NOT_FOUND:
    case DT_IMAGEIO_IOERROR:
      return result_at(error, DD_IO_ERROR, DD_STAGE_DECODE, load_status,
                       "Native image read failed (darktable load status %d)", load_status);
    case DT_IMAGEIO_LOAD_FAILED:
    case DT_IMAGEIO_UNSUPPORTED_FORMAT:
    case DT_IMAGEIO_UNSUPPORTED_CAMERA:
    case DT_IMAGEIO_UNSUPPORTED_FEATURE:
    case DT_IMAGEIO_FILE_CORRUPTED:
    case DT_IMAGEIO_UNRECOGNIZED:
      return result_at(error, DD_DECODE_FAILED, DD_STAGE_DECODE, load_status,
                       "Native decoder rejected the image (darktable load status %d)", load_status);
    case DT_IMAGEIO_CACHE_FULL:
      return result_at(error, DD_MEMORY_FAILED, DD_STAGE_DECODE, load_status,
                       "Native decoder could not allocate image data");
    default:
      return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0,
                       "Native export pipeline or format writer failed; see native diagnostics");
  }
}

static dd_status check_render_request(dd_image_handle image, const char *output, uint32_t max_dimension,
                                      dd_error *error)
{
  if(lifecycle != READY || !image || image != active_handle)
    return result(error, DD_INVALID_STATE, "Invalid or closed image handle");
  if(!absolute_path(output) || max_dimension > 32768 || !g_str_has_suffix(output, ".png"))
    return result(error, DD_INVALID_ARGUMENT, "Expected an absolute .png path and maximum dimension 0..32768");
  if(g_file_test(output, G_FILE_TEST_EXISTS))
    return result_at(error, DD_IO_ERROR, DD_STAGE_OUTPUT, 0, "Refusing to overwrite existing output: %s", output);
  return DD_OK;
}

/* Creates an empty file beside output; the caller writes it and publishes it with publish_output. */
static dd_status stage_output(const char *output, char **staged, dd_error *error)
{
  char *temporary_output = g_strdup_printf("%s.droidtable-XXXXXX", output);
  int temporary_fd = g_mkstemp(temporary_output);
  if(temporary_fd < 0)
  {
    int saved_errno = errno;
    g_free(temporary_output);
    return result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                     "Cannot stage output beside the requested path: %s", g_strerror(saved_errno));
  }
  if(!g_close(temporary_fd, NULL))
  {
    int saved_errno = errno;
    g_unlink(temporary_output);
    g_free(temporary_output);
    return result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                     "Cannot close staged output file: %s", g_strerror(saved_errno));
  }
  *staged = temporary_output;
  return DD_OK;
}

static dd_status publish_output(const char *staged, const char *output, const char *message, dd_error *error)
{
  dd_status status;
  GStatBuf file_info;
  if(g_stat(staged, &file_info))
  {
    int saved_errno = errno;
    status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                       "Cannot inspect the written output: %s", g_strerror(saved_errno));
  }
  else if(!S_ISREG(file_info.st_mode) || file_info.st_size <= 0)
    status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                       "Format writer returned success without a nonempty output file");
  else
  {
    GFile *source = g_file_new_for_path(staged);
    GFile *destination = g_file_new_for_path(output);
    GError *io_error = NULL;
    if(!g_file_move(source, destination, G_FILE_COPY_NONE, NULL, NULL, NULL, &io_error))
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0, "Cannot publish completed output: %s",
                         io_error ? io_error->message : "unknown I/O error");
    else
      status = result(error, DD_OK, "%s", message);
    g_clear_error(&io_error);
    g_object_unref(destination);
    g_object_unref(source);
  }
  return status;
}

/* Removes a staged file after a failed render; reports where it remains if that fails too. */
static dd_status discard_staged(dd_status status, const char *staged, dd_error *error)
{
  if(status != DD_OK && g_file_test(staged, G_FILE_TEST_EXISTS) && g_unlink(staged))
  {
    int saved_errno = errno;
    status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                       "Render failed with status %d; temporary output remains at %s: %s",
                       status, staged, g_strerror(saved_errno));
  }
  return status;
}

dd_status dd_host_render(dd_image_handle image, const char *output, uint32_t max_dimension, dd_error *error)
{
  G_LOCK(engine);
  char *temporary_output = NULL;
  dd_status status = check_render_request(image, output, max_dimension, error);
  if(status == DD_OK) status = stage_output(output, &temporary_output, error);
  if(status == DD_OK)
  {
    dt_imageio_module_format_t *format = dt_imageio_get_format_by_name("png");
    dt_imageio_module_data_t *parameters = format ? format->get_params(format) : NULL;
    if(!format)
      status = result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                         "PNG format module became unavailable after initialization");
    else if(!parameters)
      status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0,
                         "Cannot allocate PNG format parameters");
    else
    {
      parameters->max_width = parameters->max_height = max_dimension;
      parameters->style[0] = '\0';
      parameters->style_append = TRUE;
      dt_export_metadata_t metadata = { .flags = dt_lib_export_metadata_default_flags(), .list = NULL };
      gboolean failed = dt_imageio_export(active_id, temporary_output, format, parameters,
                                          TRUE, FALSE, FALSE, 1.0, TRUE, FALSE,
                                          DT_COLORSPACE_SRGB, NULL, DT_INTENT_RELATIVE_COLORIMETRIC,
                                          NULL, NULL, 1, 1, &metadata);
      format->free_params(format, parameters);
      status = failed ? render_failure(error) : publish_output(temporary_output, output, "Rendered RGB48 PNG", error);
    }
    status = discard_staged(status, temporary_output, error);
    g_free(temporary_output);
  }
  G_UNLOCK(engine);
  return status;
}

/* Export formats and the format settings (darktablerc keys below plugins/imageio/format/<format>/) a caller may
 * set. These are the keys each format module's get_params reads; everything else keeps the engine's value. */
#define EXPORT_SETTING_VALUE_MAX 128
#define EXPORT_PATTERN_MAX 1024
#define EXPORT_DIMENSION_MAX (32768u * 100u)
static const struct
{
  const char *format;
  const char *keys[11];
} export_formats[] = {
  { "jpeg", { "quality", "subsample", NULL } },
  { "png", { "bpp", "compression", NULL } },
  { "tiff", { "bpp", "compress", "compresslevel", "pixelformat", "shortfile", NULL } },
  { "pdf", { "title", "size", "orientation", "border", "dpi", "rotate", "icc", "bpp", "compression", "mode", NULL } },
  { "ppm", { NULL } },
  { "pfm", { NULL } },
};

static int export_format_index(const char *format)
{
  for(size_t i = 0; format && i < G_N_ELEMENTS(export_formats); ++i)
    if(!strcmp(export_formats[i].format, format)) return (int)i;
  return -1;
}

static gboolean export_key_allowed(int format, const char *key)
{
  for(const char *const *allowed = export_formats[format].keys; key && *allowed; ++allowed)
    if(!strcmp(*allowed, key)) return TRUE;
  return FALSE;
}

static gboolean printable_text(const char *text, size_t max_length)
{
  if(!text || strlen(text) > max_length || !g_utf8_validate(text, -1, NULL)) return FALSE;
  for(const unsigned char *c = (const unsigned char *)text; *c; ++c)
    if(*c < 0x20 || *c == 0x7f) return FALSE;
  return TRUE;
}

/* The output profiles of darktable's export module (libs/export.c), with DT_COLORSPACE_NONE = image settings. */
static gboolean export_profile_allowed(int32_t type)
{
  switch(type)
  {
    case DT_COLORSPACE_NONE:
    case DT_COLORSPACE_SRGB:
    case DT_COLORSPACE_ADOBERGB:
    case DT_COLORSPACE_LIN_REC709:
    case DT_COLORSPACE_LIN_REC2020:
    case DT_COLORSPACE_REC709:
    case DT_COLORSPACE_PROPHOTO_RGB:
    case DT_COLORSPACE_PQ_REC2020:
    case DT_COLORSPACE_HLG_REC2020:
    case DT_COLORSPACE_PQ_P3:
    case DT_COLORSPACE_HLG_P3:
    case DT_COLORSPACE_DISPLAY_P3: return TRUE;
    default: return FALSE;
  }
}

static dd_status check_export_request(dd_image_handle image, const char *output, const dd_export_options *options,
                                      char *name, uint32_t name_size, int *format, dd_error *error)
{
  if(lifecycle != READY || !image || image != active_handle)
    return result(error, DD_INVALID_STATE, "Invalid or closed image handle");
  if(!absolute_path(output) || !options || options->struct_size < sizeof(dd_export_options) || !name
     || name_size < 2)
    return result(error, DD_INVALID_ARGUMENT, "Expected an absolute output path, export options and a name buffer");
  *format = export_format_index(options->format);
  if(*format < 0) return result(error, DD_INVALID_ARGUMENT, "Unsupported export format");
  if(options->setting_count > 16 || (options->setting_count && !options->settings))
    return result(error, DD_INVALID_ARGUMENT, "Invalid export format settings");
  for(uint32_t i = 0; i < options->setting_count; ++i)
    if(!export_key_allowed(*format, options->settings[i].key)
       || !printable_text(options->settings[i].value, EXPORT_SETTING_VALUE_MAX))
      return result(error, DD_INVALID_ARGUMENT, "Format setting not allowed for %s: %s", options->format,
                    options->settings[i].key ? options->settings[i].key : "(null)");
  if(options->max_width > EXPORT_DIMENSION_MAX || options->max_height > EXPORT_DIMENSION_MAX)
    return result(error, DD_INVALID_ARGUMENT, "Maximum export size out of range");
  if(options->is_scaling && !(isfinite(options->scale_factor) && options->scale_factor > 0.0
                              && options->scale_factor <= 100.0))
    return result(error, DD_INVALID_ARGUMENT, "Scale factor must be in (0, 100]");
  if(!export_profile_allowed(options->icc_type) || options->icc_intent < 0 || options->icc_intent > DT_INTENT_LAST)
    return result(error, DD_INVALID_ARGUMENT, "Unsupported output profile or rendering intent");
  if(!printable_text(options->pattern, EXPORT_PATTERN_MAX) || !*options->pattern)
    return result(error, DD_INVALID_ARGUMENT, "Invalid export file name pattern");
  if(g_file_test(output, G_FILE_TEST_EXISTS))
    return result_at(error, DD_IO_ERROR, DD_STAGE_OUTPUT, 0, "Refusing to overwrite existing output: %s", output);
  return DD_OK;
}

/* The path darktable's disk storage would write (imageio/storage/disk.c store(): variable expansion, the
 * $(FILE_NAME) fallback for a pattern that expands to a directory, the format extension), returned relative to
 * the RAW's folder with '/' separators. Paths that leave that folder are rejected. */
static dd_status expand_export_name(const char *requested, dt_imageio_module_format_t *format,
                                    dt_imageio_module_data_t *parameters, gboolean upscale, char *name,
                                    uint32_t name_size, dd_error *error)
{
  char input[PATH_MAX] = { 0 };
  dt_image_full_path(active_id, input, sizeof(input), NULL);
  char pattern[DT_MAX_PATH_FOR_PARAMS];
  g_strlcpy(pattern, requested, sizeof(pattern));
  dt_variables_params_t *variables = NULL;
  dt_variables_params_init(&variables);
  dt_variables_set_max_width_height(variables, parameters->max_width, parameters->max_height);
  dt_variables_set_upscale(variables, upscale);
  char *expanded = NULL;
  for(int attempt = 0; attempt < 2; ++attempt)
  {
    gchar *fixed = dt_util_fix_path(pattern);
    g_strlcpy(pattern, fixed, sizeof(pattern));
    g_free(fixed);
    variables->filename = input;
    variables->jobcode = "export";
    variables->imgid = active_id;
    variables->sequence = 1;
    g_free(expanded);
    expanded = dt_variables_expand(variables, pattern, TRUE);
    const size_t length = strlen(expanded);
    if(attempt == 0 && length && (expanded[length - 1] == '/' || expanded[length - 1] == '\\')
       && snprintf(pattern, sizeof(pattern), "%s" G_DIR_SEPARATOR_S "$(FILE_NAME)", requested) < (int)sizeof(pattern))
      continue;
    break;
  }
  dt_variables_params_destroy(variables);
  char *file = g_strdup_printf("%s.%s", expanded, format->extension(parameters));
  char *folder = g_path_get_dirname(input);
  g_free(expanded);
#ifdef _WIN32
  g_strdelimit(file, "\\", '/');
  g_strdelimit(folder, "\\", '/');
#endif
  dd_status status = DD_OK;
  const size_t folder_length = strlen(folder);
  if(strncmp(file, folder, folder_length) || file[folder_length] != '/')
    status = result(error, DD_INVALID_ARGUMENT, "The export pattern must stay inside the RAW's folder");
  else
  {
    const char *relative = file + folder_length + 1;
    gchar **parts = g_strsplit(relative, "/", -1);
    for(gchar **part = parts; status == DD_OK && *part; ++part)
      if(!**part || !strcmp(*part, ".") || !strcmp(*part, "..") || strchr(*part, '\\') || strchr(*part, ':')
         || !printable_text(*part, 255))
        status = result(error, DD_INVALID_ARGUMENT, "The export pattern expands to an invalid path: %s", relative);
    g_strfreev(parts);
    if(status == DD_OK && strlen(relative) >= name_size)
      status = result(error, DD_INVALID_ARGUMENT, "The expanded export name is too long");
    if(status == DD_OK) g_strlcpy(name, relative, name_size);
  }
  g_free(folder);
  g_free(file);
  return status;
}

dd_status dd_host_export(dd_image_handle image, const char *output, const dd_export_options *options, char *name,
                         uint32_t name_size, dd_error *error)
{
  G_LOCK(engine);
  if(name && name_size) name[0] = '\0';
  int format_index = -1;
  char *temporary_output = NULL;
  dd_status status = check_export_request(image, output, options, name, name_size, &format_index, error);
  dt_imageio_module_format_t *format = NULL;
  dt_imageio_module_data_t *parameters = NULL;
  if(status == DD_OK && !(format = dt_imageio_get_format_by_name(options->format)))
    status = result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0, "The %s format module is unavailable",
                       options->format);
  /* get_params and some writers (jpeg subsample, pdf) read the format's darktablerc keys, as darktable reads the
   * persisted settings; apply the requested values for the whole export and restore them afterwards. */
  char *previous[16] = { NULL };
  char *keys[16] = { NULL };
  uint32_t applied = 0;
  if(status == DD_OK)
  {
    for(; applied < options->setting_count; ++applied)
    {
      keys[applied] = g_strdup_printf("plugins/imageio/format/%s/%s", options->format, options->settings[applied].key);
      previous[applied] = dt_conf_get_string(keys[applied]);
      dt_conf_set_string(keys[applied], options->settings[applied].value);
    }
    parameters = format->get_params(format);
    if(!parameters)
      status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate %s format parameters",
                         options->format);
  }
  if(status == DD_OK)
  {
    /* control/jobs/control_jobs.c _control_export_job_run: the format's own limit (the disk storage has none). */
    uint32_t width = 0, height = 0;
    format->dimension(format, parameters, &width, &height);
    parameters->max_width = (options->max_width != 0 && width != 0) ? MIN(width, options->max_width)
                                                                    : MAX(width, options->max_width);
    parameters->max_height = (options->max_height != 0 && height != 0) ? MIN(height, options->max_height)
                                                                       : MAX(height, options->max_height);
    parameters->style[0] = '\0';
    parameters->style_append = TRUE;
    status = expand_export_name(options->pattern, format, parameters, options->upscale != 0, name, name_size, error);
  }
  if(status == DD_OK) status = stage_output(output, &temporary_output, error);
  if(status == DD_OK)
  {
    dt_export_metadata_t metadata = { .flags = dt_lib_export_metadata_default_flags(), .list = NULL };
    const gboolean failed = dt_imageio_export(active_id, temporary_output, format, parameters,
                                              options->high_quality != 0, options->upscale != 0,
                                              options->is_scaling != 0,
                                              options->is_scaling ? options->scale_factor : 1.0, TRUE, FALSE,
                                              (dt_colorspaces_color_profile_type_t)options->icc_type, NULL,
                                              (dt_iop_color_intent_t)options->icc_intent, NULL, NULL, 1, 1,
                                              &metadata);
    status = failed ? render_failure(error) : publish_output(temporary_output, output, "Exported image", error);
    status = discard_staged(status, temporary_output, error);
    g_free(temporary_output);
  }
  if(parameters) format->free_params(format, parameters);
  for(uint32_t i = applied; i-- > 0;)
  {
    dt_conf_set_string(keys[i], previous[i]);
    g_free(previous[i]);
    g_free(keys[i]);
  }
  if(status != DD_OK && name && name_size) name[0] = '\0';
  G_UNLOCK(engine);
  return status;
}

/* Loads the open image the way an export does and builds a pipe that keeps its nodes and cache lines. */
static dd_status create_preview(int levels, dd_error *error)
{
  dt_dev_init(&preview.dev, FALSE);
  dt_dev_load_image(&preview.dev, active_id);
  dt_mipmap_cache_get(&preview.input, active_id, DT_MIPMAP_FULL, DT_MIPMAP_BLOCKING, 'r');
  if(!preview.input.buf || !preview.input.width || !preview.input.height)
  {
    dt_mipmap_cache_release(&preview.input);
    dt_dev_cleanup(&preview.dev);
    return render_failure(error);
  }
  /* Size 0: cache lines are allocated on demand and trimmed to available memory / fraction. */
  dt_dev_pixelpipe_init_cached(&preview.pipe, 0, PREVIEW_CACHE_ENTRIES, PREVIEW_CACHE_MEMORY_FRACTION);
  preview.pipe.type = DT_DEV_PIXELPIPE_EXPORT;
  preview.pipe.levels = levels;
  preview.pipe.store_all_raster_masks = FALSE;
  dt_ioppr_resync_modules_order(&preview.dev);
  dt_dev_pixelpipe_set_icc(&preview.pipe, DT_COLORSPACE_SRGB, NULL, DT_INTENT_RELATIVE_COLORIMETRIC);
  dt_dev_pixelpipe_set_input(&preview.pipe, &preview.dev, (float *)preview.input.buf,
                             preview.input.width, preview.input.height, preview.input.iscale);
  dt_dev_pixelpipe_create_nodes(&preview.pipe, &preview.dev);
  preview.ready = TRUE;
  return DD_OK;
}

static double preview_scale(int width, int height)
{
  const double scale_x = width > 0 ? fmin((double)width / preview.pipe.processed_width, 1.0) : 1.0;
  const double scale_y = height > 0 ? fmin((double)height / preview.pipe.processed_height, 1.0) : 1.0;
  return fmin(scale_x, scale_y);
}

/* Runs the steps of a non-high-quality export (downscaling right after demosaic) on the persistent pipe and
 * converts its float output to 16-bit RGB like the export does, into a buffer of its own. */
static dd_status process_preview(uint32_t max_dimension, uint16_t **pixels, int *out_width, int *out_height,
                                 dt_iop_module_t *mask_module, uint32_t maskdisplay, dd_error *error)
{
  dt_dev_pixelpipe_t *pipe = &preview.pipe;
  /* Channel view ('c' over a blendif slider in the GUI, blend_gui.c): the pipe runs WITH gamma so gamma.c's
     _channel_display_* renders the channel false color exactly like desktop; the mask (alpha) comes along. */
  const gboolean channel_display = mask_module && (maskdisplay & DT_DEV_PIXELPIPE_DISPLAY_CHANNEL);
  dt_dev_pixelpipe_synch_all(pipe, &preview.dev);
  apply_focus_skip(pipe);
  /* Mask render: run the pipe only up to [mask_module] and honor its request_mask_display (engine build,
     blend.c engine guard), so the blend writes the module's mask into the buffer alpha and the pipe output
     IS that buffer. Disabling happens after synch_all, which would otherwise re-enable from history. */
  GList *disabled_after = NULL;
  /* A plain "show mask" render (no channel bits) is one pass up to [mask_module] whose output ALPHA is the mask;
     the RGB there is in the target's blend colorspace (Lab for bilat), so only the mask is returned and the app
     tints it over the preview it already shows. Like the GUI's mask-display toggle (dt_iop_refresh_center) only
     the cache lines from the target on are invalidated, before and after, so upstream work stays cached. */
  const gboolean plain_mask = mask_module && !channel_display && !filmic_mask_mode;
  /* filmic's highlight mask parameters, taken from its synched pipe piece below */
  float filmic_normalize = 0.0f, filmic_feather = 0.0f;
  gboolean filmic_data = FALSE;
  if(mask_module)
  {
    pipe->mask_display = DT_DEV_PIXELPIPE_DISPLAY_NONE;
    /* mask_display is not part of the piece hash, so a warm cache could serve the target's output from the
       previous normal render and skip the blend */
    if(plain_mask) dt_dev_pixelpipe_cache_invalidate_later(pipe, mask_module->iop_order, "mask display on: ");
    else pipe->cache_obsolete = TRUE;
    if(!filmic_mask_mode) mask_module->request_mask_display = maskdisplay ? maskdisplay : DT_DEV_PIXELPIPE_DISPLAY_MASK;
    if(plain_mask)
    {
      gboolean past_target = FALSE;
      for(GList *node = pipe->nodes; node; node = node->next)
      {
        dt_dev_pixelpipe_iop_t *piece = node->data;
        if(piece->module == mask_module) { past_target = TRUE; continue; }
        /* like the GUI's mask-display bypass: distorting modules (crop, lens, ...) must still run so the
           mask render has the same geometry as the preview; only pixel-content modules after the target
           are disabled, so the mask alpha survives to the pipe output */
        if(past_target && piece->enabled && !(piece->module->operation_tags() & IOP_TAG_DISTORT))
        {
          piece->enabled = FALSE;
          disabled_after = g_list_append(disabled_after, piece);
        }
      }
    }
    else
    {
      for(GList *node = pipe->nodes; node; node = node->next)
      {
        dt_dev_pixelpipe_iop_t *piece = node->data;
        /* filmic's highlight mask is computed from its input: the module itself does not run */
        if(filmic_mask_mode && piece->module == mask_module && piece->enabled)
        {
          /* filmicrgb.c commit_params' reconstruct_feather and normalize, which process passes to
             mask_clipped_pixels; the piece holds the history's values (the preview dev's module keeps its
             defaults, so reading mask_module->params ignored every threshold/transition edit) */
          if(piece->data)
          {
            memcpy(&filmic_feather, (const uint8_t *)piece->data + DD_FILMIC_DATA_FEATHER_OFFSET, 4);
            memcpy(&filmic_normalize, (const uint8_t *)piece->data + DD_FILMIC_DATA_NORMALIZE_OFFSET, 4);
            filmic_data = TRUE;
          }
          piece->enabled = FALSE;
          disabled_after = g_list_append(disabled_after, piece);
        }
      }
    }
  }
  dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                  &pipe->processed_width, &pipe->processed_height);
  int width = max_dimension, height = max_dimension;
  if(width == 0 && height == 0)
  {
    width = pipe->processed_width;
    height = pipe->processed_height;
  }
  double scale = preview_scale(width, height);
  float origin[2] = { 0.0f, 0.0f };
  if(dt_dev_distort_backtransform_plus(&preview.dev, pipe, 0.0, DT_DEV_TRANSFORM_DIR_ALL, origin, 1))
  {
    if(width == 0) width = pipe->processed_width;
    if(height == 0) height = pipe->processed_height;
    scale = preview_scale(width, height);
  }
  const int processed_width = floor(scale * pipe->processed_width);
  const int processed_height = floor(scale * pipe->processed_height);
  if(processed_width < 1 || processed_height < 1)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "Preview has no pixels after scaling");

  dt_dev_pixelpipe_iop_t *finalscale = NULL;
  for(const GList *nodes = g_list_last(pipe->nodes); nodes; nodes = g_list_previous(nodes))
  {
    dt_dev_pixelpipe_iop_t *node = nodes->data;
    if(dt_iop_module_is_finalscale(node->module))
    {
      finalscale = node;
      break;
    }
  }
  if(finalscale) finalscale->enabled = FALSE;
  gboolean failed = channel_display
      ? dt_dev_pixelpipe_process(pipe, &preview.dev, 0, 0, processed_width, processed_height, scale, DT_DEVICE_NONE)
      : dt_dev_pixelpipe_process_no_gamma(pipe, &preview.dev, 0, 0, processed_width, processed_height, scale);
  /* the lines from the target on hold mask-display data under normal hashes: drop them like the GUI's
     mask-display toggle, so the next normal preview recomputes only from the target */
  if(plain_mask) dt_dev_pixelpipe_cache_invalidate_later(pipe, mask_module->iop_order, "mask display off: ");
  const size_t count = (size_t)processed_width * processed_height;
  if(finalscale) finalscale->enabled = TRUE;
  if(mask_module)
  {
    for(GList *l = disabled_after; l; l = l->next) ((dt_dev_pixelpipe_iop_t *)l->data)->enabled = TRUE;
    g_list_free(disabled_after);
    mask_module->request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_NONE;
    pipe->mask_display = DT_DEV_PIXELPIPE_DISPLAY_NONE;
  }
  const float *output = (const float *)pipe->backbuf;
  if(failed || !output)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0,
                     "Native preview pipeline failed; see native diagnostics");
  if(mask_module && filmic_mask_mode && !filmic_data)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "The filmic rgb instance is not active in the pipe");

  uint16_t *converted = g_try_malloc(sizeof(uint16_t) * 4 * count);
  if(!converted)
    return result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate the preview output buffer");
  const uint8_t *output8 = (const uint8_t *)pipe->backbuf; /* gamma's 8-bit output in channel-display mode */
  for(size_t k = 0; k < count; k++)
  {
    if(channel_display)
    {
      /* gamma already rendered the channel view (gamma.c _channel_display_*), 8-bit RGBA in the backbuf */
      for(int i = 0; i < 3; i++) converted[4 * k + i] = (uint16_t)output8[4 * k + i] * 257;
      converted[4 * k + 3] = 0;
    }
    else if(mask_module && filmic_mask_mode)
    {
      /* filmicrgb.c mask_clipped_pixels, shown like display_mask (gray) through the sRGB output */
      const float *in = output + 4 * k;
      const float pix_max = sqrtf(in[0] * in[0] + in[1] * in[1] + in[2] * in[2]);
      const float argument = -pix_max * filmic_normalize + filmic_feather;
      const float m = CLAMP(1.0f / (1.0f + exp2f(argument)), 0.0f, 1.0f);
      const float s = m <= 0.0031308f ? 12.92f * m : 1.055f * powf(m, 1.0f / 2.4f) - 0.055f;
      for(int i = 0; i < 3; i++) converted[4 * k + i] = roundf(CLAMP(s, 0.0f, 1.0f) * 0xffff);
      converted[4 * k + 3] = 0;
    }
    else if(mask_module)
    {
      /* plain "show mask": the mask itself as gray (the pipe output alpha, out[BCH] = mask in the blend rows);
         the app tints it yellow over its own preview, so the photo under the overlay never changes */
      const uint16_t m = roundf(CLAMP(output[4 * k + 3], 0.0f, 1.0f) * 0xffff);
      for(int i = 0; i < 3; i++) converted[4 * k + i] = m;
      converted[4 * k + 3] = 0;
    }
    else
    {
      for(int i = 0; i < 3; i++) converted[4 * k + i] = roundf(CLAMP(output[4 * k + i] * 0xffff, 0, 0xffff));
      converted[4 * k + 3] = 0;
    }
  }
  *pixels = converted;
  *out_width = processed_width;
  *out_height = processed_height;
  return DD_OK;
}

/* Shared body of dd_host_render_preview and dd_host_render_mask. With [mask_module] non-NULL the pipe renders
 * that module's mask (request_mask_display, blend.c) instead of the image, like darktable's "show mask". A plain
 * mask render keeps the preview (process_preview invalidates the cache lines it touched); the channel view and
 * filmic's highlight mask flush the whole cache, so their preview is dropped afterwards. */
static dd_status render_preview_png(dd_image_handle image, const char *output, uint32_t max_dimension,
                                    dt_iop_module_t *mask_module, uint32_t maskdisplay, dd_error *error)
{
  char *temporary_output = NULL;
  dd_status status = check_render_request(image, output, max_dimension, error);
  if(status == DD_OK) status = stage_output(output, &temporary_output, error);
  if(status == DD_OK)
  {
    dt_imageio_module_format_t *format = dt_imageio_get_format_by_name("png");
    dt_imageio_module_data_t *parameters = format ? format->get_params(format) : NULL;
    uint16_t *pixels = NULL;
    int width = 0, height = 0;
    if(!format)
      status = result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                         "PNG format module became unavailable after initialization");
    else if(!parameters)
      status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate PNG format parameters");
    else if(!preview.ready)
      status = create_preview(format->levels(parameters), error);
    /* Mask render: process_preview runs the pipe only up to [mask_module] with request_mask_display set
       (honored headless in the engine build, blend.c engine guard), so the blend writes the module's mask
       into the pipe output alpha; the mask is exactly what darktable would tint yellow in the GUI. */
    if(status == DD_OK)
      status = process_preview(max_dimension, &pixels, &width, &height, mask_module, maskdisplay, error);
    /* plain mask render: the PNG is the mask as gray, the app tints it over its preview; the channel view
       and the filmic highlight mask are drawn as-is (see process_preview) */
    if(status == DD_OK)
    {
      parameters->max_width = parameters->max_height = max_dimension;
      parameters->width = width;
      parameters->height = height;
      parameters->style[0] = '\0';
      if(format->write_image(parameters, temporary_output, pixels, DT_COLORSPACE_SRGB, NULL, NULL, 0,
                             active_id, 1, 1, &preview.pipe, FALSE))
        status = result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "PNG writer failed for the preview");
      else
        status = publish_output(temporary_output, output,
                                mask_module ? "Rendered RGB48 mask preview PNG" : "Rendered RGB48 preview PNG", error);
    }
    g_free(pixels);
    if(parameters) format->free_params(format, parameters);
    const gboolean plain_mask = mask_module && !filmic_mask_mode && !(maskdisplay & DT_DEV_PIXELPIPE_DISPLAY_CHANNEL);
    if(status != DD_OK || (mask_module && !plain_mask)) free_preview();
    status = discard_staged(status, temporary_output, error);
    g_free(temporary_output);
  }
  return status;
}

/* Builds the zoomed-view pipe on the preview's develop and full-resolution input (both must exist). */
static dd_status create_detail(int levels, dd_error *error)
{
  if(detail.ready) return DD_OK;
  /* Size 0: cache lines on demand, trimmed to available memory / fraction (half the preview's share). */
  dt_dev_pixelpipe_init_cached(&detail.pipe, 0, DETAIL_CACHE_ENTRIES, DETAIL_CACHE_MEMORY_FRACTION);
  detail.pipe.type = DT_DEV_PIXELPIPE_EXPORT;
  detail.pipe.levels = levels;
  detail.pipe.store_all_raster_masks = FALSE;
  dt_dev_pixelpipe_set_icc(&detail.pipe, DT_COLORSPACE_SRGB, NULL, DT_INTENT_RELATIVE_COLORIMETRIC);
  dt_dev_pixelpipe_set_input(&detail.pipe, &preview.dev, (float *)preview.input.buf,
                             preview.input.width, preview.input.height, preview.input.iscale);
  dt_dev_pixelpipe_create_nodes(&detail.pipe, &preview.dev);
  detail.ready = TRUE;
  return result(error, DD_OK, "Zoomed-view pipe created");
}

/* Runs the zoomed-view pipe for [rect] (x0, y0, x1, y1 fractions of the preview of [preview_max_dimension]) at the
 * scale that makes the rectangle [target_width] pixels wide, at most 1:1 (desktop's full pipe at 100 %). Like
 * desktop's dt_dev_process_image_job the pipe processes only that rectangle at that scale (the modules widen their
 * input region as they need); the output is 16-bit RGB like the preview (dd_host_render_region writes it as 8-bit).
 * [out_rect] is the rectangle actually
 * rendered (whole output pixels), in the same preview fractions, then the preview's width and height. */
static dd_status process_region(uint32_t preview_max_dimension, const float rect[4], uint32_t target_width,
                                uint16_t **pixels, int *out_width, int *out_height, float out_rect[DD_REGION_RESULT_COUNT],
                                dd_error *error)
{
  dt_dev_pixelpipe_t *pipe = &detail.pipe;
  dt_dev_pixelpipe_synch_all(pipe, &preview.dev);
  apply_focus_skip(pipe);
  dt_dev_pixelpipe_get_dimensions(pipe, &preview.dev, pipe->iwidth, pipe->iheight,
                                  &pipe->processed_width, &pipe->processed_height);
  const double full_w = pipe->processed_width, full_h = pipe->processed_height;
  if(full_w < 1.0 || full_h < 1.0)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "The image has no pixels");
  /* the preview's own frame: process_preview renders floor(s_p * full) pixels, so a preview fraction f is
     f * floor(s_p * full) / s_p full-resolution pixels */
  const double sx_p = fmin((double)preview_max_dimension / full_w, 1.0);
  const double sy_p = fmin((double)preview_max_dimension / full_h, 1.0);
  const double s_p = fmin(sx_p, sy_p);
  const double frame_w = floor(s_p * full_w) / s_p, frame_h = floor(s_p * full_h) / s_p;
  const double rect_w = (rect[2] - rect[0]) * frame_w;
  double scale = fmin((double)target_width / rect_w, 1.0);
  /* keep the output within the size limit in both directions */
  const double rect_h = (rect[3] - rect[1]) * frame_h;
  if(rect_w * scale > DD_REGION_MAX_SIDE) scale = DD_REGION_MAX_SIDE / rect_w;
  if(rect_h * scale > DD_REGION_MAX_SIDE) scale = DD_REGION_MAX_SIDE / rect_h;
  const int limit_w = (int)floor(scale * full_w), limit_h = (int)floor(scale * full_h);
  const int x = CLAMP((int)floor(rect[0] * frame_w * scale), 0, MAX(limit_w - 1, 0));
  const int y = CLAMP((int)floor(rect[1] * frame_h * scale), 0, MAX(limit_h - 1, 0));
  const int width = CLAMP((int)ceil(rect[2] * frame_w * scale), x + 1, limit_w) - x;
  const int height = CLAMP((int)ceil(rect[3] * frame_h * scale), y + 1, limit_h) - y;
  if(width < 1 || height < 1)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "The zoomed region has no pixels");

  dt_dev_pixelpipe_iop_t *finalscale = NULL;
  for(const GList *nodes = g_list_last(pipe->nodes); nodes; nodes = g_list_previous(nodes))
  {
    dt_dev_pixelpipe_iop_t *node = nodes->data;
    if(dt_iop_module_is_finalscale(node->module))
    {
      finalscale = node;
      break;
    }
  }
  if(finalscale) finalscale->enabled = FALSE;
  const gboolean failed = dt_dev_pixelpipe_process_no_gamma(pipe, &preview.dev, x, y, width, height, (float)scale);
  if(finalscale) finalscale->enabled = TRUE;
  const float *output = (const float *)pipe->backbuf;
  if(failed || !output)
    return result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0,
                     "Native zoomed-view pipeline failed; see native diagnostics");
  const size_t count = (size_t)width * height;
  uint16_t *converted = g_try_malloc(sizeof(uint16_t) * 4 * count);
  if(!converted)
    return result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate the zoomed-view output buffer");
  for(size_t k = 0; k < count; k++)
  {
    for(int i = 0; i < 3; i++) converted[4 * k + i] = roundf(CLAMP(output[4 * k + i] * 0xffff, 0, 0xffff));
    converted[4 * k + 3] = 0;
  }
  out_rect[0] = (float)(x / (frame_w * scale));
  out_rect[1] = (float)(y / (frame_h * scale));
  out_rect[2] = (float)((x + width) / (frame_w * scale));
  out_rect[3] = (float)((y + height) / (frame_h * scale));
  /* the preview the fractions refer to: process_preview's floor(s_p * full) pixels */
  out_rect[4] = (float)floor(s_p * full_w);
  out_rect[5] = (float)floor(s_p * full_h);
  *pixels = converted;
  *out_width = width;
  *out_height = height;
  return DD_OK;
}

dd_status dd_host_render_region(dd_image_handle image, const char *output, uint32_t preview_max_dimension,
                                const float rect[4], uint32_t target_width, float out_rect[DD_REGION_RESULT_COUNT],
                                dd_error *error)
{
  G_LOCK(engine);
  char *temporary_output = NULL;
  dd_status status = check_render_request(image, output, preview_max_dimension, error);
  if(status == DD_OK && preview_max_dimension == 0)
    status = result(error, DD_INVALID_ARGUMENT, "The zoomed view needs the preview's maximum dimension");
  else if(status == DD_OK && (!rect || !out_rect || target_width < 1 || target_width > DD_REGION_MAX_SIDE))
    status = result(error, DD_INVALID_ARGUMENT, "The zoomed view needs a rectangle and a width of 1 to %d pixels",
                    DD_REGION_MAX_SIDE);
  else if(status == DD_OK
          && !(rect[0] >= 0.0f && rect[1] >= 0.0f && rect[2] <= 1.0f && rect[3] <= 1.0f
               && rect[0] < rect[2] && rect[1] < rect[3]))
    status = result(error, DD_INVALID_ARGUMENT, "The zoomed rectangle must lie inside the preview");
  if(status == DD_OK) status = stage_output(output, &temporary_output, error);
  if(status == DD_OK)
  {
    dt_imageio_module_format_t *format = dt_imageio_get_format_by_name("png");
    /* the zoomed view only goes on screen (decoded to 8 bits there): an 8-bit PNG with fast compression halves the
       bytes and saves most of the encoding time; darktable's PNG module reads both from its configuration */
    const char *bpp_key = "plugins/imageio/format/png/bpp", *compression_key = "plugins/imageio/format/png/compression";
    const gboolean had_bpp = dt_conf_key_exists(bpp_key), had_compression = dt_conf_key_exists(compression_key);
    const int saved_bpp = had_bpp ? dt_conf_get_int(bpp_key) : 0;
    const int saved_compression = had_compression ? dt_conf_get_int(compression_key) : 0;
    dt_conf_set_int(bpp_key, 8);
    dt_conf_set_int(compression_key, 1);
    dt_imageio_module_data_t *parameters = format ? format->get_params(format) : NULL;
    if(had_bpp) dt_conf_set_int(bpp_key, saved_bpp);
    if(had_compression) dt_conf_set_int(compression_key, saved_compression);
    uint16_t *pixels = NULL;
    uint8_t *pixels8 = NULL;
    int width = 0, height = 0;
    if(!format)
      status = result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0,
                         "PNG format module became unavailable after initialization");
    else if(!parameters)
      status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate PNG format parameters");
    else if(!preview.ready)
    {
      /* the preview pipe always runs at the 16-bit PNG levels (render_preview_png) */
      status = create_preview(IMAGEIO_RGB | IMAGEIO_INT16, error);
    }
    if(status == DD_OK) status = create_detail(preview.pipe.levels, error);
    if(status == DD_OK)
      status = process_region(preview_max_dimension, rect, target_width, &pixels, &width, &height, out_rect, error);
    if(status == DD_OK)
    {
      const size_t count = (size_t)width * height;
      pixels8 = g_try_malloc(4 * count);
      if(!pixels8)
        status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_RENDER, 0, "Cannot allocate the zoomed-view 8-bit buffer");
      else
        for(size_t k = 0; k < 4 * count; k++) pixels8[k] = (uint8_t)((pixels[k] * 255u + 32767u) / 65535u);
    }
    if(status == DD_OK)
    {
      parameters->max_width = parameters->max_height = 0;
      parameters->width = width;
      parameters->height = height;
      parameters->style[0] = '\0';
      if(format->write_image(parameters, temporary_output, pixels8, DT_COLORSPACE_SRGB, NULL, NULL, 0,
                             active_id, 1, 1, &detail.pipe, FALSE))
        status = result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0, "PNG writer failed for the zoomed view");
      else
        status = publish_output(temporary_output, output, "Rendered RGB24 zoomed-view PNG", error);
    }
    g_free(pixels);
    g_free(pixels8);
    if(parameters) format->free_params(format, parameters);
    if(status != DD_OK) free_preview();
    status = discard_staged(status, temporary_output, error);
    g_free(temporary_output);
  }
  G_UNLOCK(engine);
  return status;
}

/* The mask renders look their module up in the preview develop: create it the way render_preview_png does
 * (PNG levels), since a plain mask render keeps it for the following normal previews. */
static dd_status ensure_preview(dd_error *error)
{
  if(preview.ready) return DD_OK;
  dt_imageio_module_format_t *format = dt_imageio_get_format_by_name("png");
  dt_imageio_module_data_t *parameters = format ? format->get_params(format) : NULL;
  if(!format || !parameters)
    return result_at(error, DD_MISSING_RESOURCE, DD_STAGE_RESOURCE, 0, "PNG format module is unavailable");
  const dd_status status = create_preview(format->levels(parameters), error);
  format->free_params(format, parameters);
  return status;
}

dd_status dd_host_render_preview(dd_image_handle image, const char *output, uint32_t max_dimension,
                                 dd_error *error)
{
  G_LOCK(engine);
  dd_status status = render_preview_png(image, output, max_dimension, NULL, 0, error);
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_render_mask(dd_image_handle image, const char *operation, int32_t priority,
                              const char *output, uint32_t max_dimension, uint32_t maskdisplay, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = check_render_request(image, output, max_dimension, error);
  dt_iop_module_t *module = NULL;
  if(status == DD_OK && (!operation || !*operation || priority < 0))
    status = result(error, DD_INVALID_ARGUMENT, "The mask preview needs an operation and a priority >= 0");
  else if(status == DD_OK && !preview.ready)
    status = ensure_preview(error);
  if(status == DD_OK && operation)
  {
    for(GList *entry = preview.dev.iop; entry && !module; entry = entry->next)
    {
      dt_iop_module_t *candidate = entry->data;
      if(!strcmp(candidate->op, operation) && candidate->multi_priority == priority) module = candidate;
    }
    if(!module)
      status = result(error, DD_UNSUPPORTED_EDIT, "No such module instance in the preview pipe");
    else if(!(module->flags() & IOP_FLAGS_SUPPORTS_BLENDING))
      status = result(error, DD_UNSUPPORTED_EDIT, "The module cannot carry a mask");
  }
  if(status == DD_OK) status = render_preview_png(image, output, max_dimension, module, maskdisplay, error);
  G_UNLOCK(engine);
  return status;
}

/* filmicrgb.c v6 params size (116 bytes), as ModuleLayouts.FILMIC mirrors it. */
#define DD_FILMIC_PARAMS_SIZE 116

dd_status dd_host_render_filmic_mask(dd_image_handle image, int32_t priority, const char *output,
                                     uint32_t max_dimension, dd_error *error)
{
  G_LOCK(engine);
  dd_status status = check_render_request(image, output, max_dimension, error);
  dt_iop_module_t *module = NULL;
  if(status == DD_OK && priority < 0)
    status = result(error, DD_INVALID_ARGUMENT, "The highlight mask needs a priority >= 0");
  else if(status == DD_OK && !preview.ready)
    status = ensure_preview(error);
  if(status == DD_OK)
  {
    for(GList *entry = preview.dev.iop; entry && !module; entry = entry->next)
    {
      dt_iop_module_t *candidate = entry->data;
      if(!strcmp(candidate->op, "filmicrgb") && candidate->multi_priority == priority) module = candidate;
    }
    if(!module)
      status = result(error, DD_UNSUPPORTED_EDIT, "No such filmic rgb instance in the preview pipe");
    else if(module->params_size != DD_FILMIC_PARAMS_SIZE)
      status = result(error, DD_UNSUPPORTED_MODULE_VERSION, "Unsupported filmic rgb params size");
  }
  if(status == DD_OK)
  {
    filmic_mask_mode = TRUE;
    status = render_preview_png(image, output, max_dimension, module, 0, error);
    filmic_mask_mode = FALSE;
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_preview_full_size(dd_image_handle image, float out[2], dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Open image handle required for the full size");
  else if(!out)
    status = result(error, DD_INVALID_ARGUMENT, "The full size needs an output");
  else if(!preview.ready || preview.pipe.processed_width <= 0 || preview.pipe.processed_height <= 0)
    status = result(error, DD_INVALID_STATE, "No preview has been rendered yet");
  else
  {
    /* process_preview's dt_dev_pixelpipe_get_dimensions at the full-resolution input: the processed image at 1:1 */
    out[0] = (float)preview.pipe.processed_width;
    out[1] = (float)preview.pipe.processed_height;
    status = result(error, DD_OK, "Full size of the processed image");
  }
  G_UNLOCK(engine);
  return status;
}
/* retouch.c v3 params size and the offset of preview_levels[3] (after rt_forms[300], algorithm, num_scales,
 * curr_scale and merge_from_scale), as ModuleLayouts.RETOUCH mirrors it. */
#define DD_RETOUCH_PARAMS_SIZE 13260
#define DD_RETOUCH_PREVIEW_LEVELS_OFFSET 13216

dd_status dd_host_render_retouch_scale(dd_image_handle image, int32_t priority, int32_t auto_levels,
                                       const char *output, uint32_t max_dimension, float levels_out[3],
                                       dd_error *error)
{
  G_LOCK(engine);
  dd_status status = check_render_request(image, output, max_dimension, error);
  dt_iop_module_t *module = NULL;
  if(status == DD_OK && (priority < 0 || !levels_out))
    status = result(error, DD_INVALID_ARGUMENT, "The retouch scale needs a priority >= 0 and a levels output");
  else if(status == DD_OK && !preview.ready)
    status = ensure_preview(error);
  if(status == DD_OK)
  {
    for(GList *entry = preview.dev.iop; entry && !module; entry = entry->next)
    {
      dt_iop_module_t *candidate = entry->data;
      if(!strcmp(candidate->op, "retouch") && candidate->multi_priority == priority) module = candidate;
    }
    if(!module)
      status = result(error, DD_UNSUPPORTED_EDIT, "No such retouch instance in the preview pipe");
    else if(module->params_size != DD_RETOUCH_PARAMS_SIZE)
      status = result(error, DD_UNSUPPORTED_MODULE_VERSION, "Unsupported retouch params size");
  }
  if(status == DD_OK)
  {
    /* desktop's "display wavelet scale": the retouch.c engine guard returns the current scale through
       request_mask_display PASSTHRU (the modules after it run without blending, like the GUI's full pipe) and
       computes desktop's auto levels on the OUTPUT bit. The display state is not part of the cache hash, so the
       lines from retouch on are dropped before, and the whole preview after (like the filmic highlight mask). */
    module->request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_PASSTHRU
                                   | (auto_levels ? DT_DEV_PIXELPIPE_DISPLAY_OUTPUT : 0);
    dt_dev_pixelpipe_cache_invalidate_later(&preview.pipe, module->iop_order, "retouch scale on: ");
    status = render_preview_png(image, output, max_dimension, NULL, 0, error);
    module->request_mask_display = DT_DEV_PIXELPIPE_DISPLAY_NONE;
    if(status == DD_OK)
    {
      /* the levels the render used: the instance's committed preview_levels, or the auto levels the engine
         guard computed into the piece's params */
      const dt_dev_pixelpipe_iop_t *piece = NULL;
      for(GList *node = preview.pipe.nodes; node && !piece; node = node->next)
        if(((dt_dev_pixelpipe_iop_t *)node->data)->module == module) piece = node->data;
      if(piece && piece->data)
        memcpy(levels_out, (const uint8_t *)piece->data + DD_RETOUCH_PREVIEW_LEVELS_OFFSET, 3 * sizeof(float));
      else
        status = result(error, DD_EXPORT_FAILED, "The retouch instance is not in the preview pipe");
    }
    free_preview();
  }
  G_UNLOCK(engine);
  return status;
}
dd_status dd_host_close(dd_image_handle image, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Invalid or closed image handle");
  else
  {
    const dt_imgid_t closing = active_id;
    free_preview();
    focus.set = FALSE;
    if(active_develop_ready)
    {
      dt_dev_cleanup(&active_develop);
      active_develop_ready = FALSE;
    }
    g_clear_pointer(&active_raw_path, g_free);
    if(active_sidecar_generated && active_sidecar_path) g_unlink(active_sidecar_path);
    active_sidecar_generated = FALSE;
    g_clear_pointer(&active_sidecar_path, g_free);
    g_clear_pointer(&opened_sidecar_bytes, g_free);
    xmlFreeDoc(expected_sidecar);
    expected_sidecar = NULL;
    dt_image_remove(closing);
    /* dt_image_remove clears only the thumbnail mip levels. The full RAW buffer and the float
     * preview buffer would otherwise stay cached (about 100 MiB per 50 MP image) until the
     * cache's entry limit evicts them, and their ids could be reused by a later image. */
    dt_mipmap_cache_evict_at_size(closing, DT_MIPMAP_FULL);
    dt_mipmap_cache_evict_at_size(closing, DT_MIPMAP_F);
    active_id = NO_IMGID;
    active_handle = 0;
    status = result(error, DD_OK, "Closed image");
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_shutdown(dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || active_handle)
    status = result(error, DD_INVALID_STATE, "Close the image before shutting down a ready engine");
  else
  {
    dt_cleanup();
    g_clear_pointer(&candidate_directory, g_free);
    g_strfreev(initialization_arguments);
    initialization_arguments = NULL;
    lifecycle = FINISHED;
    status = result(error, DD_OK, "Engine shut down; reinitialization is not supported");
  }
  G_UNLOCK(engine);
  return status;
}
