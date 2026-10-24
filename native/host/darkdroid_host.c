// SPDX-License-Identifier: GPL-3.0-or-later
#include "darkdroid_host.h"

#include "common/darktable.h"
#include "common/database.h"
#include "common/exif.h"
#include "common/film.h"
#include "common/image.h"
#include "common/image_cache.h"
#include "common/iop_order.h"
#include "common/mipmap_cache.h"
#include "control/conf.h"
#include "develop/blend.h"
#include "develop/imageop.h"
#include "imageio/imageio_common.h"
#include "imageio/imageio_module.h"

#include <glib/gstdio.h>
#include <libxml/parser.h>
#include <libxml/xpath.h>
#include <libxml/xpathInternals.h>
#include <errno.h>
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
    case DD_UNSUPPORTED_HISTORY: return DD_STAGE_SIDECAR;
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
        "darkdroid-host", "--library", ":memory:", "--disable-opencl",
        "--configdir", options->config_directory, "--cachedir", options->cache_directory,
        "--tmpdir", options->temporary_directory, "--datadir", options->resource_directory,
        "--moduledir", options->module_directory,
        "--conf", "opencl=false", "--conf", "write_sidecar_files=never",
        "--conf", "plugins/imageio/format/png/bpp=16",
        "--conf", "plugins/imageio/format/png/compression=5", NULL
      };
      int count = G_N_ELEMENTS(arguments) - 1;
      initialization_arguments = g_new0(char *, count + 1);
      for(int i = 0; i < count; ++i) initialization_arguments[i] = g_strdup(arguments[i]);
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
        lifecycle = READY;
        status = result(error, DD_OK, "Initialized CPU-only darktable engine");
      }
      g_free(mutable_arguments);
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_open(const char *raw, const char *sidecar, dd_image_handle *image, dd_error *error)
{
  if(image) *image = 0;
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || active_handle)
    status = result(error, DD_INVALID_STATE, "Engine must be ready with no open image");
  else if(!image || !absolute_path(raw) || !absolute_path(sidecar))
    status = result(error, DD_INVALID_ARGUMENT, "Image, sidecar and result handle are required");
  else if(!g_file_test(raw, G_FILE_TEST_IS_REGULAR))
    status = result_at(error, DD_IO_ERROR, DD_STAGE_INPUT, 0, "RAW image is not a readable regular file: %s", raw);
  else if(!g_file_test(sidecar, G_FILE_TEST_IS_REGULAR))
    status = result_at(error, DD_IO_ERROR, DD_STAGE_SIDECAR, 0, "Sidecar is not a readable regular file: %s", sidecar);
  else if((status = validate_history(sidecar, NO_IMGID, error)) == DD_OK)
  {
    char *directory = g_path_get_dirname(raw);
    dt_film_t film;
    dt_filmid_t film_id = dt_film_new(&film, directory);
    g_free(directory);
    dt_imgid_t id = dt_is_valid_filmid(film_id) ? dt_image_import(film_id, raw, TRUE, FALSE) : NO_IMGID;
    if(!dt_is_valid_imgid(id))
      status = result(error, DD_IMPORT_FAILED, "Native RAW import failed");
    else
    {
      dt_image_t *native_image = dt_image_cache_get(id, 'w');
      if(!native_image)
        status = result(error, DD_IMPORT_FAILED, "Native image cache lookup failed");
      else
      {
        gboolean failed = dt_exif_xmp_read(native_image, sidecar, FALSE);
        dt_image_cache_write_release(native_image, DT_IMAGE_CACHE_RELAXED);
        if(failed)
          status = result(error, DD_INVALID_SIDECAR, "Native XMP import failed");
        else if((status = validate_history(sidecar, id, error)) == DD_OK)
        {
          active_id = id;
          *image = active_handle = next_handle++;
          status = result(error, DD_OK, "Opened image with current-version history");
        }
      }
      if(status != DD_OK) dt_image_remove(id);
    }
  }
  G_UNLOCK(engine);
  return status;
}

dd_status dd_host_render(dd_image_handle image, const char *output, uint32_t max_dimension, dd_error *error)
{
  G_LOCK(engine);
  dd_status status;
  if(lifecycle != READY || !image || image != active_handle)
    status = result(error, DD_INVALID_STATE, "Invalid or closed image handle");
  else if(!absolute_path(output) || max_dimension > 32768 || !g_str_has_suffix(output, ".png"))
    status = result(error, DD_INVALID_ARGUMENT, "Expected an absolute .png path and maximum dimension 0..32768");
  else if(g_file_test(output, G_FILE_TEST_EXISTS))
    status = result_at(error, DD_IO_ERROR, DD_STAGE_OUTPUT, 0,
                       "Refusing to overwrite existing output: %s", output);
  else
  {
    char *temporary_output = g_strdup_printf("%s.darkdroid-XXXXXX", output);
    int temporary_fd = g_mkstemp(temporary_output);
    if(temporary_fd < 0)
    {
      int saved_errno = errno;
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                         "Cannot stage output beside the requested path: %s",
                         g_strerror(saved_errno));
      g_free(temporary_output);
      G_UNLOCK(engine);
      return status;
    }
    if(!g_close(temporary_fd, NULL))
    {
      int saved_errno = errno;
      g_unlink(temporary_output);
      status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                         "Cannot close staged output file: %s", g_strerror(saved_errno));
      g_free(temporary_output);
      G_UNLOCK(engine);
      return status;
    }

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
      if(failed)
      {
        const dt_image_t *native_image = dt_image_cache_get(active_id, 'r');
        dt_imageio_retval_t load_status = native_image ? native_image->load_status : DT_IMAGEIO_OK;
        if(native_image) dt_image_cache_read_release(native_image);
        switch(load_status)
        {
          case DT_IMAGEIO_FILE_NOT_FOUND:
          case DT_IMAGEIO_IOERROR:
            status = result_at(error, DD_IO_ERROR, DD_STAGE_DECODE, load_status,
                               "Native image read failed (darktable load status %d)", load_status);
            break;
          case DT_IMAGEIO_LOAD_FAILED:
          case DT_IMAGEIO_UNSUPPORTED_FORMAT:
          case DT_IMAGEIO_UNSUPPORTED_CAMERA:
          case DT_IMAGEIO_UNSUPPORTED_FEATURE:
          case DT_IMAGEIO_FILE_CORRUPTED:
          case DT_IMAGEIO_UNRECOGNIZED:
            status = result_at(error, DD_DECODE_FAILED, DD_STAGE_DECODE, load_status,
                               "Native decoder rejected the image (darktable load status %d)", load_status);
            break;
          case DT_IMAGEIO_CACHE_FULL:
            status = result_at(error, DD_MEMORY_FAILED, DD_STAGE_DECODE, load_status,
                               "Native decoder could not allocate image data");
            break;
          default:
            status = result_at(error, DD_EXPORT_FAILED, DD_STAGE_RENDER, 0,
                               "Native export pipeline or PNG writer failed; see native diagnostics");
            break;
        }
      }
      else
      {
        GStatBuf file_info;
        int stat_result = g_stat(temporary_output, &file_info);
        if(stat_result)
        {
          int saved_errno = errno;
          status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                             "Cannot inspect the rendered PNG: %s", g_strerror(saved_errno));
        }
        else if(!S_ISREG(file_info.st_mode) || file_info.st_size <= 0)
          status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                             "PNG writer returned success without a nonempty output file");
        else
        {
          GFile *source = g_file_new_for_path(temporary_output);
          GFile *destination = g_file_new_for_path(output);
          GError *io_error = NULL;
          if(!g_file_move(source, destination, G_FILE_COPY_NONE, NULL, NULL, NULL, &io_error))
            status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                               "Cannot publish completed PNG: %s",
                               io_error ? io_error->message : "unknown I/O error");
          else
            status = result(error, DD_OK, "Rendered RGB48 PNG");
          g_clear_error(&io_error);
          g_object_unref(destination);
          g_object_unref(source);
        }
      }
    }
    if(status != DD_OK && g_file_test(temporary_output, G_FILE_TEST_EXISTS))
    {
      if(g_unlink(temporary_output))
      {
        int saved_errno = errno;
        status = result_at(error, DD_OUTPUT_FAILED, DD_STAGE_OUTPUT, 0,
                           "Render failed with status %d; temporary output remains at %s: %s",
                           status, temporary_output, g_strerror(saved_errno));
      }
    }
    g_free(temporary_output);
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
    g_strfreev(initialization_arguments);
    initialization_arguments = NULL;
    lifecycle = FINISHED;
    status = result(error, DD_OK, "Engine shut down; reinitialization is not supported");
  }
  G_UNLOCK(engine);
  return status;
}
