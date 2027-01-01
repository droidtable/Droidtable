// SPDX-License-Identifier: GPL-3.0-or-later
/* Proof tool for a RAW without a sidecar (Step 5 precondition): initializes the engine, opens the RAW with
 * sidecar = NULL, optionally applies one native module edit, writes the verified first sidecar and renders.
 *
 *   host-default-probe RESOURCES MODULES WORKSPACE RAW DIMENSION [EDIT_OPERATION PARAMS_FILE PRIORITY]...
 *
 * The edit group may be repeated: one native history item per group, in order. PRIORITY may carry a switch,
 * `0:on` or `0:off`, which also switches the module on or off with the edit (dd_host_set_module_state).
 * A PRIORITY of `mask:PRIORITY[:on|:off][:label]` instead applies a mask edit (dd_host_set_module_mask) and
 * consumes two more arguments: BLEND_FILE (the new 420-byte blendop_params) and FORMS_FILE (the complete
 * resulting form list as an M1 TLV blob; pass an empty-forms TLV to clear all drawn forms).
 * With the environment variable DD_PROBE_SIDECAR the RAW is opened with that sidecar instead of none.
 * With DD_PROBE_WORKFLOW the RAW is first opened and closed once with the startup workflow, then
 * dd_host_set_workflow switches to the given workflow  before the proof runs. * With DD_PROBE_PREVIEW=1 the probe also proves dd_host_render_preview: it writes sidecar-N.xmp and
 * preview-N.png before the edits (N = 0) and after each edit group (N = 1, 2, ...), then preview-repeat.png
 * without a change, and prints the time of each preview render.
 * With DD_PROBE_REGION=x0,y0,x1,y1:WIDTH (protocol 19) every preview step also renders that zoomed rectangle
 * (dd_host_render_region, fractions of the preview) as region-N.png plus the rendered rectangle in region-N.txt and
 * prints its time; DD_PROBE_REGION_LAST=1 renders it only after the last (repeat) preview; DD_PROBE_REGION_FULL=1 adds
 * preview-full.png, the whole image at full resolution, at the end.
 * With DD_PROBE_MASK_GEOMETRY=GRID the probe writes mask-geometry.txt (dd_host_mask_geometry after all edits:
 * With DD_PROBE_BLENDING_OPS=1 the probe writes blending-ops.txt (dd_host_blending_operations of the
 * open image: the comma-separated operations with IOP_FLAGS_SUPPORTS_BLENDING, right after the open).
 * the grid size, then one float per line).
 * With DD_PROBE_MODULE_GEOMETRY=GRID:OPERATION:PRIORITY the probe writes module-geometry.txt (dd_host_module_geometry
 * of that instance after all edits, same layout).
 *
 * Outputs in WORKSPACE: sidecar.xmp (the first sidecar), render.png, and default-params.bin / default-params.bin.original
 * are not written here; derive edit params from sidecar.xmp with tools/prepare_host_edit_params.py. */
#include "droidtable_host.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#ifdef _WIN32
#include <windows.h>
#endif

static int read_file(const char *path, uint8_t **data, uint32_t *size)
{
  FILE *file = fopen(path, "rb");
  if(!file) return 0;
  if(fseek(file, 0, SEEK_END)) { fclose(file); return 0; }
  long length = ftell(file);
  if(length <= 0 || fseek(file, 0, SEEK_SET)) { fclose(file); return 0; }
  uint8_t *buffer = malloc((size_t)length);
  int ok = buffer && fread(buffer, 1, (size_t)length, file) == (size_t)length;
  fclose(file);
  if(!ok) { free(buffer); return 0; }
  *data = buffer;
  *size = (uint32_t)length;
  return 1;
}

static int report(const char *step, dd_status status, const dd_error *error)
{
  printf("%s status=%d stage=%d native=%d message=%s\n", step, status, error->stage, error->native_code,
         status == DD_OK ? "ok" : error->message);
  fflush(stdout);
  return status == DD_OK;
}

static double now_ms(void)
{
  struct timespec time;
  timespec_get(&time, TIME_UTC);
  return time.tv_sec * 1000.0 + time.tv_nsec / 1e6;
}

/* Protocol 19 (DD_PROBE_REGION=x0,y0,x1,y1:WIDTH): the zoomed-view rectangle rendered after every preview, or with
 * DD_PROBE_REGION_LAST=1 only after the last ("repeat") one, so its pipe starts from nothing there. */
static float region_rect[4];
static uint32_t region_width;
static int region_last_only;

/* Writes sidecar-N.xmp and preview-N.png (or preview-NAME.png) for the preview proof; with DD_PROBE_REGION also
 * region-NAME.png and region-NAME.txt (the rendered rectangle, one fraction per line). */
static int preview_step(dd_image_handle image, const char *workspace, const char *name, unsigned long dimension,
                        int with_sidecar, dd_error *error)
{
  char path[4200];
  if(with_sidecar)
  {
    snprintf(path, sizeof(path), "%s/sidecar-%s.xmp", workspace, name);
    if(!report("preview-sidecar", dd_host_write_sidecar(image, path, error), error)) return 0;
  }
  snprintf(path, sizeof(path), "%s/preview-%s.png", workspace, name);
  const double start = now_ms();
  const dd_status status = dd_host_render_preview(image, path, (uint32_t)dimension, error);
  printf("preview %s ms=%.1f\n", name, now_ms() - start);
  if(!report("preview", status, error)) return 0;
  if(region_width && (!region_last_only || !strcmp(name, "repeat")))
  {
    float rendered[DD_REGION_RESULT_COUNT];
    snprintf(path, sizeof(path), "%s/region-%s.png", workspace, name);
    const double region_start = now_ms();
    const dd_status region = dd_host_render_region(image, path, (uint32_t)dimension, region_rect, region_width,
                                                   rendered, error);
    printf("region %s ms=%.1f\n", name, now_ms() - region_start);
    if(!report("region", region, error)) return 0;
    snprintf(path, sizeof(path), "%s/region-%s.txt", workspace, name);
    FILE *file = fopen(path, "w");
    if(!file) return 0;
    for(int k = 0; k < DD_REGION_RESULT_COUNT; k++) fprintf(file, "%.9g\n", rendered[k]);
    fclose(file);
  }
  return 1;
}

static int run(int argc, char **argv)
{
  if(argc < 6)
  {
    fprintf(stderr, "usage: host-default-probe RESOURCES MODULES WORKSPACE RAW DIMENSION "
                    "[EDIT_OPERATION PARAMS_FILE PRIORITY]... (PRIORITY `mask:P[:on|:off][:label]` takes "
                    "BLEND_FILE FORMS_FILE as two more arguments)\n");
    return 2;
  }
  char config[4096], cache[4096], temporary[4096], sidecar[4096], png[4096];
  if(strlen(argv[3]) > 4000) return 2;
  snprintf(config, sizeof(config), "%s/config", argv[3]);
  snprintf(cache, sizeof(cache), "%s/cache", argv[3]);
  snprintf(temporary, sizeof(temporary), "%s/tmp", argv[3]);
  snprintf(sidecar, sizeof(sidecar), "%s/sidecar.xmp", argv[3]);
  snprintf(png, sizeof(png), "%s/render.png", argv[3]);
  const unsigned long dimension = strtoul(argv[5], NULL, 10);

  dd_host_options options = { config, cache, temporary, argv[1], argv[2] };
  dd_error error = { 0 };
  dd_image_handle image = 0;
  int failed = 1;
  if(!report("initialize", dd_host_initialize(&options, &error), &error)) return 1;
  const char *workflow = getenv("DD_PROBE_WORKFLOW");
  if(workflow && *workflow)
  {
    /* switch at runtime, after an image was opened with the startup workflow, as the app does */
    if(!report("warm-open", dd_host_open(argv[4], NULL, &image, &error), &error)) goto shutdown;
    if(!report("warm-close", dd_host_close(image, &error), &error)) goto shutdown;
    image = 0;
    if(!report("workflow", dd_host_set_workflow(workflow, &error), &error)) goto shutdown;
  }
  const char *sidecar_path = getenv("DD_PROBE_SIDECAR");
  if(!report("open", dd_host_open(argv[4], sidecar_path && *sidecar_path ? sidecar_path : NULL, &image, &error), &error))
    goto shutdown;
  dd_history_report history;
  if(!report("report", dd_host_get_history_report(image, &history, &error), &error)) goto close;
  printf("history count=%u end=%u masks=%u order=%u editable=%u editable_ext=%u\n", history.history_count,
         history.history_end, history.mask_history_count, history.iop_order_version, history.editable_modules,
         history.editable_modules_ext);
  const char *blending_ops = getenv("DD_PROBE_BLENDING_OPS");
  if(blending_ops && !strcmp(blending_ops, "1"))
  {
    char ops[2048];
    if(report("blending-ops", dd_host_blending_operations(image, ops, sizeof(ops), &error), &error))
    {
      char ops_path[4200];
      snprintf(ops_path, sizeof(ops_path), "%s/blending-ops.txt", argv[3]);
      FILE *ops_file = fopen(ops_path, "w");
      if(ops_file) { fputs(ops, ops_file); fputc('\n', ops_file); fclose(ops_file); }
    }
  }
  const char *image_options = getenv("DD_PROBE_IMAGE_OPTIONS");
  if(image_options && !strcmp(image_options, "1"))
  {
    char text[1024];
    if(report("image-options", dd_host_image_options(image, text, sizeof(text), &error), &error))
    {
      char options_path[4200];
      snprintf(options_path, sizeof(options_path), "%s/image-options.txt", argv[3]);
      FILE *options_file = fopen(options_path, "w");
      if(options_file) { fputs(text, options_file); fclose(options_file); }
    }
  }
  const char *hue_box = getenv("DD_PROBE_HUE_BOX");
  if(hue_box && *hue_box)
  {
    double box[4];
    if(sscanf(hue_box, "%lf,%lf,%lf,%lf", &box[0], &box[1], &box[2], &box[3]) == 4)
    {
      double hue = 0.0;
      if(!report("hue-auto", dd_host_hue_auto(image, box, &hue, &error), &error)) goto close;
      printf("hue-auto value=%.6f box=%.4f,%.4f,%.4f,%.4f\n", hue, box[0], box[1], box[2], box[3]);
    }
    else fprintf(stderr, "bad DD_PROBE_HUE_BOX (expected x0,y0,x1,y1)\n");
  }
  const char *agx_box = getenv("DD_PROBE_AGX_BOX");
  if(agx_box && *agx_box)
  {
    double box[4];
    if(sscanf(agx_box, "%lf,%lf,%lf,%lf", &box[0], &box[1], &box[2], &box[3]) == 4)
    {
      double values[3] = { 0.0, 0.0, 0.0 };
      for(int stat = DD_AGX_PICK_MIN; stat <= DD_AGX_PICK_LUMINANCE; stat++)
        if(!report("agx-pick", dd_host_agx_pick(image, box, 0, stat, &values[stat], &error), &error)) goto close;
      printf("agx-pick min=%.9g max=%.9g luminance=%.9g\n", values[0], values[1], values[2]);
      double ev = 0.0;
      if(!report("effective-exposure", dd_host_effective_exposure(image, &ev, &error), &error)) goto close;
      printf("effective-exposure value=%.9g\n", ev);
    }
    else fprintf(stderr, "bad DD_PROBE_AGX_BOX (expected x0,y0,x1,y1)\n");
  }
  const char *defaults_op = getenv("DD_PROBE_DEFAULTS_OP");
  if(defaults_op && *defaults_op)
  {
    uint8_t buffer[16384];
    uint32_t size = 0, modversion = 0;
    const char *defaults_priority = getenv("DD_PROBE_DEFAULTS_PRIORITY");
    const int32_t priority = defaults_priority ? (int32_t)atoi(defaults_priority) : 0;
    if(!report("module-defaults", dd_host_module_defaults(image, defaults_op, priority, buffer, sizeof(buffer), &size,
                                                          &modversion, &error), &error)) goto close;
    printf("module-defaults-priority=%d\n", priority);
    printf("module-defaults op=%s modversion=%u size=%u hex=", defaults_op, modversion, size);
    for(uint32_t i = 0; i < size; i++) printf("%02x", buffer[i]);
    printf("\n");
  }
  const char *stats_spec = getenv("DD_PROBE_STATS");
  if(stats_spec && *stats_spec)
  {
    char op[64] = { 0 };
    int priority = 0;
    double box[4];
    if(sscanf(stats_spec, "%63[^:]:%d:%lf,%lf,%lf,%lf", op, &priority, &box[0], &box[1], &box[2], &box[3]) == 6)
    {
      float stats[DD_PICK_STATS_COUNT];
      if(!report("pick-stats", dd_host_pick_stats(image, op, priority, box, stats, &error), &error)) goto close;
      printf("pick-stats");
      for(int i = 0; i < DD_PICK_STATS_COUNT; i++) printf(" %.9g", stats[i]);
      printf("\n");
    }
    else fprintf(stderr, "bad DD_PROBE_STATS (expected op:priority:x0,y0,x1,y1)\n");
  }
  const char *preview_mode = getenv("DD_PROBE_PREVIEW");
  const int previews = preview_mode && !strcmp(preview_mode, "1");
  const char *region_env = getenv("DD_PROBE_REGION");
  if(region_env && *region_env
     && sscanf(region_env, "%f,%f,%f,%f:%u", &region_rect[0], &region_rect[1], &region_rect[2], &region_rect[3],
               &region_width) != 5)
  {
    fprintf(stderr, "DD_PROBE_REGION needs x0,y0,x1,y1:WIDTH\n");
    goto close;
  }
  const char *region_last = getenv("DD_PROBE_REGION_LAST");
  region_last_only = region_last && !strcmp(region_last, "1");
  const char *focus_env = getenv("DD_PROBE_FOCUS");
  if(focus_env && *focus_env)
  {
    /* protocol 18: the module in focus (dd_host_set_focus) for every preview and geometry after it, plus its
       focus frame (dd_host_focus_frame) as focus-frame.txt, one value per line */
    char *op = strdup(focus_env);
    char *colon = op ? strchr(op, ':') : NULL;
    if(!colon) { fprintf(stderr, "DD_PROBE_FOCUS needs operation:priority\n"); free(op); goto close; }
    *colon = '\0';
    const int32_t priority = (int32_t)strtol(colon + 1, NULL, 10);
    const dd_status focused = dd_host_set_focus(image, op, priority, &error);
    free(op);
    if(!report("focus", focused, &error)) goto close;
    float frame[DD_FOCUS_FRAME_COUNT];
    if(!report("focus-frame", dd_host_focus_frame(image, frame, DD_FOCUS_FRAME_COUNT, &error), &error)) goto close;
    char path[4200];
    snprintf(path, sizeof(path), "%s/focus-frame.txt", argv[3]);
    FILE *file = fopen(path, "w");
    if(!file) goto close;
    for(uint32_t k = 0; k < DD_FOCUS_FRAME_COUNT; k++) fprintf(file, "%.9g\n", frame[k]);
    fclose(file);
  }
  if(previews && !preview_step(image, argv[3], "0", dimension, 1, &error)) goto close;
  int step = 0;
  for(int i = 6; i < argc;)
  {
    uint8_t *params = NULL;
    uint32_t size = 0;
    if(!read_file(argv[i + 1], &params, &size)) { fprintf(stderr, "cannot read params\n"); goto close; }
    const char *priority_arg = argv[i + 2];
    const int mask_edit = strncmp(priority_arg, "mask:", 5) == 0;
    uint8_t *blend = NULL, *forms = NULL;
    uint32_t blend_size = 0, forms_size = 0;
    if(mask_edit)
    {
      if(i + 4 >= argc) { fprintf(stderr, "mask edit needs BLEND_FILE FORMS_FILE\n"); free(params); goto close; }
      /* "-" means the argument is absent: no blend params / drawn forms unchanged. */
      if(strcmp(argv[i + 3], "-") && !read_file(argv[i + 3], &blend, &blend_size)) { fprintf(stderr, "cannot read blend\n"); free(params); goto close; }
      if(strcmp(argv[i + 4], "-") && !read_file(argv[i + 4], &forms, &forms_size)) { fprintf(stderr, "cannot read forms\n"); free(params); free(blend); goto close; }
    }
    char *end = NULL;
    const int32_t priority = (int32_t)strtol(priority_arg + (mask_edit ? 5 : 0), &end, 10);
    /* The priority argument may carry ":on"/":off" and then a ":label" for the instance's multi_name. */
    const char *label = NULL;
    int32_t enabled = -1;
    if(end && (!strcmp(end, ":on") || !strcmp(end, ":off")))
    {
      enabled = !strcmp(end, ":on") ? 1 : 0;
      const char *rest = end + 3;
      if(*rest == ':') label = rest + 1;
    }
    else if(end && *end == ':')
      label = end + 1;
    dd_status status;
    if(mask_edit)
      status = dd_host_set_module_mask(image, argv[i], priority, params, size, enabled >= 0 ? enabled : 1, label,
                                       blend, blend_size, forms, forms_size, &error);
    else if(enabled >= 0)
      status = dd_host_set_module_state(image, argv[i], priority, params, size, enabled, label, &error);
    else
      status = dd_host_set_module_params(image, argv[i], priority, params, size, label, &error);
    free(params);
    free(blend);
    free(forms);
    if(!report("edit", status, &error)) goto close;
    step++;
    char name[16];
    snprintf(name, sizeof(name), "%d", step);
    if(previews && !preview_step(image, argv[3], name, dimension, 1, &error)) goto close;
    i += mask_edit ? 5 : 3;
  }
  if(previews && !preview_step(image, argv[3], "repeat", dimension, 0, &error)) goto close;
  const char *region_full = getenv("DD_PROBE_REGION_FULL");
  if(region_full && !strcmp(region_full, "1"))
  {
    /* the whole image at full resolution through the preview pipe, to compare the zoomed rectangles with */
    char path[4200];
    snprintf(path, sizeof(path), "%s/preview-full.png", argv[3]);
    const double start = now_ms();
    const dd_status status = dd_host_render_preview(image, path, 0, &error);
    printf("preview full ms=%.1f\n", now_ms() - start);
    if(!report("preview-full", status, &error)) goto close;
  }
  const char *geometry_grid = getenv("DD_PROBE_MASK_GEOMETRY");
  if(geometry_grid && *geometry_grid)
  {
    /* the mask geometry after all edits, one float per line, for tools/check_mask_geometry.py */
    const uint32_t grid = (uint32_t)strtoul(geometry_grid, NULL, 10);
    const uint32_t count = DD_MASK_GEOMETRY_COUNT(grid);
    float *values = calloc(count, sizeof(float));
    if(!values) goto close;
    const double start = now_ms();
    const dd_status status = dd_host_mask_geometry(image, grid, values, count, &error);
    printf("mask-geometry grid=%u ms=%.1f\n", grid, now_ms() - start);
    if(!report("mask-geometry", status, &error)) { free(values); goto close; }
    char path[4200];
    snprintf(path, sizeof(path), "%s/mask-geometry.txt", argv[3]);
    FILE *file = fopen(path, "w");
    if(!file) { free(values); goto close; }
    fprintf(file, "%u\n", grid);
    for(uint32_t k = 0; k < count; k++) fprintf(file, "%.9g\n", values[k]);
    fclose(file);
    free(values);
  }
  const char *module_geometry = getenv("DD_PROBE_MODULE_GEOMETRY");
  if(module_geometry && *module_geometry)
  {
    /* one module instance's frame geometry after all edits (dd_host_module_geometry), as GRID:operation:priority;
     * module-geometry.txt has the same layout as mask-geometry.txt */
    char *spec = strdup(module_geometry);
    char *op = spec ? strchr(spec, ':') : NULL;
    char *colon = op ? strchr(op + 1, ':') : NULL;
    if(!colon) { fprintf(stderr, "DD_PROBE_MODULE_GEOMETRY needs grid:operation:priority\n"); free(spec); goto close; }
    *op++ = '\0';
    *colon = '\0';
    const uint32_t grid = (uint32_t)strtoul(spec, NULL, 10);
    const int32_t priority = (int32_t)strtol(colon + 1, NULL, 10);
    const uint32_t count = DD_MASK_GEOMETRY_COUNT(grid);
    float *values = calloc(count, sizeof(float));
    if(!values) { free(spec); goto close; }
    const dd_status status = dd_host_module_geometry(image, op, priority, grid, values, count, &error);
    printf("module-geometry %s:%d grid=%u\n", op, priority, grid);
    free(spec);
    if(!report("module-geometry", status, &error)) { free(values); goto close; }
    char path[4200];
    snprintf(path, sizeof(path), "%s/module-geometry.txt", argv[3]);
    FILE *file = fopen(path, "w");
    if(!file) { free(values); goto close; }
    fprintf(file, "%u\n", grid);
    for(uint32_t k = 0; k < count; k++) fprintf(file, "%.9g\n", values[k]);
    fclose(file);
    free(values);
  }
  const char *mask_preview = getenv("DD_PROBE_MASK_PREVIEW");
  if(mask_preview && *mask_preview)
  {
    /* the exact "show mask" render of one module instance, after all edits: dd_host_render_mask */
    char *op = strdup(mask_preview);
    char *colon = strchr(op, ':');
    if(!op || !colon) { fprintf(stderr, "DD_PROBE_MASK_PREVIEW needs operation:priority\n"); free(op); goto close; }
    *colon = '\0';
    const int32_t priority = (int32_t)strtol(colon + 1, NULL, 10);
    /* optional DD_PROBE_MASK_DISPLAY=bits: the dt_dev_pixelpipe_display_mask_t bits for the render
       (blend_gui.c's 'c' channel view passes DISPLAY_CHANNEL|channel, 'm' the yellow DISPLAY_MASK) */
    const char *display_env = getenv("DD_PROBE_MASK_DISPLAY");
    const uint32_t maskdisplay = display_env ? (uint32_t)strtoul(display_env, NULL, 0) : 0;
    char path[4200];
    snprintf(path, sizeof(path), "%s/mask-preview-%s-%d.png", argv[3], op, priority);
    const double start = now_ms();
    const dd_status status = dd_host_render_mask(image, op, priority, path, (uint32_t)dimension,
                                                  maskdisplay, &error);
    printf("mask-preview %s:%d ms=%.1f\n", op, priority, now_ms() - start);
    if(status == DD_OK && previews)
    {
      /* with previews: the same mask again on the warm cache, then a normal preview, which must equal the
         one before the mask render (the mask pass must not leave mask data in the preview cache) */
      snprintf(path, sizeof(path), "%s/mask-preview-%s-%d-again.png", argv[3], op, priority);
      const double again = now_ms();
      const dd_status repeated = dd_host_render_mask(image, op, priority, path, (uint32_t)dimension, maskdisplay,
                                                     &error);
      printf("mask-preview-again %s:%d ms=%.1f\n", op, priority, now_ms() - again);
      if(!report("mask-preview-again", repeated, &error)) { free(op); goto close; }
      if(!preview_step(image, argv[3], "after-mask", dimension, 0, &error)) { free(op); goto close; }
    }
    free(op);
    if(!report("mask-preview", status, &error)) goto close;
  }
  const char *filmic_mask = getenv("DD_PROBE_FILMIC_MASK");
  if(filmic_mask && *filmic_mask)
  {
    char path[4200];
    const int priority = atoi(filmic_mask);
    snprintf(path, sizeof(path), "%s/filmic-mask-%d.png", argv[3], priority);
    if(!report("filmic-mask", dd_host_render_filmic_mask(image, priority, path, (uint32_t)dimension, &error), &error))
      goto close;
  }
  /* DD_PROBE_RETOUCH_SCALE=priority[:auto]: retouch's "display wavelet scale", then a normal preview again (the
     display state must not leak into the cache) */
  const char *retouch_scale = getenv("DD_PROBE_RETOUCH_SCALE");
  if(retouch_scale && *retouch_scale)
  {
    char path[4200];
    const int priority = atoi(retouch_scale);
    const int auto_levels = strstr(retouch_scale, ":auto") != NULL;
    float levels[3] = { 0 };
    snprintf(path, sizeof(path), "%s/retouch-scale-%d%s.png", argv[3], priority, auto_levels ? "-auto" : "");
    if(!report("retouch-scale", dd_host_render_retouch_scale(image, priority, auto_levels, path, (uint32_t)dimension,
                                                             levels, &error), &error))
      goto close;
    printf("retouch-levels %.9g %.9g %.9g\n", levels[0], levels[1], levels[2]);
    if(!preview_step(image, argv[3], "after-scale", dimension, 0, &error)) goto close;
  }
  if(focus_env && *focus_env && previews)
  {
    /* the focus cleared again: the next preview must be exactly the normal one (no focused cache lines left) */
    if(!report("unfocus", dd_host_set_focus(image, NULL, 0, &error), &error)) goto close;
    if(!preview_step(image, argv[3], "unfocused", dimension, 0, &error)) goto close;
  }
  /* DD_PROBE_ASHIFT=priority:x,y,x,y,...: rotate and perspective's desktop structure space after all edits
     (protocol 24). ashift-points.txt: the input width and height, then for each (x, y) fraction the
     params-space point (DD_ASHIFT_TO_PARAMS) and that point mapped back (DD_ASHIFT_FROM_PARAMS); ashift-input.bin
     is dd_host_ashift_input's file and ashift-input.txt its five info values. */
  const char *ashift_env = getenv("DD_PROBE_ASHIFT");
  if(ashift_env && *ashift_env)
  {
    const int32_t priority = (int32_t)strtol(ashift_env, NULL, 10);
    float points[2 * DD_ASHIFT_POINTS_MAX], back[2 * DD_ASHIFT_POINTS_MAX], dims[2] = { 0 }, dims_back[2] = { 0 };
    uint32_t n = 0;
    const char *list = strchr(ashift_env, ':');
    for(char *cursor = (char *)(list ? list + 1 : ""); *cursor && n < 2 * DD_ASHIFT_POINTS_MAX;)
    {
      char *end = NULL;
      points[n++] = strtof(cursor, &end);
      if(end == cursor) break;
      cursor = *end == ',' ? end + 1 : end;
    }
    const uint32_t count = n / 2;
    if(!report("ashift-to-params", dd_host_ashift_points(image, priority, DD_ASHIFT_TO_PARAMS, points, count, dims,
                                                         &error), &error))
      goto close;
    memcpy(back, points, sizeof(float) * 2 * count);
    if(!report("ashift-from-params", dd_host_ashift_points(image, priority, DD_ASHIFT_FROM_PARAMS, back, count,
                                                           dims_back, &error), &error))
      goto close;
    char path[4200];
    snprintf(path, sizeof(path), "%s/ashift-points.txt", argv[3]);
    FILE *file = fopen(path, "w");
    if(!file) goto close;
    fprintf(file, "%.9g\n%.9g\n", dims[0], dims[1]);
    for(uint32_t k = 0; k < count; k++)
      fprintf(file, "%.9g %.9g %.9g %.9g\n", points[2 * k], points[2 * k + 1], back[2 * k], back[2 * k + 1]);
    fclose(file);
    float info[5] = { 0 };
    snprintf(path, sizeof(path), "%s/ashift-input.bin", argv[3]);
    const double start = now_ms();
    const dd_status input = dd_host_ashift_input(image, priority, path, info, &error);
    printf("ashift-input ms=%.1f\n", now_ms() - start);
    if(!report("ashift-input", input, &error)) goto close;
    snprintf(path, sizeof(path), "%s/ashift-input.txt", argv[3]);
    file = fopen(path, "w");
    if(!file) goto close;
    for(int k = 0; k < 5; k++) fprintf(file, "%.9g\n", info[k]);
    fclose(file);
    /* the normal preview must be unaffected by the extra pipe */
    if(previews && !preview_step(image, argv[3], "after-ashift", dimension, 0, &error)) goto close;
  }
  if(!report("write", dd_host_write_sidecar(image, sidecar, &error), &error)) goto close;
  if(!report("render", dd_host_render(image, png, (uint32_t)dimension, &error), &error)) goto close;
  failed = 0;
close:
  if(!report("close", dd_host_close(image, &error), &error)) failed = 1;
shutdown:
  if(!report("shutdown", dd_host_shutdown(&error), &error)) failed = 1;
  return failed;
}

#ifdef _WIN32
int wmain(int argc, wchar_t **wide)
{
  char **argv = calloc((size_t)argc + 1, sizeof(char *));
  if(!argv) return 1;
  for(int i = 0; i < argc; ++i)
  {
    int length = WideCharToMultiByte(CP_UTF8, 0, wide[i], -1, NULL, 0, NULL, NULL);
    argv[i] = malloc(length);
    if(!argv[i] || !WideCharToMultiByte(CP_UTF8, 0, wide[i], -1, argv[i], length, NULL, NULL)) return 1;
  }
  return run(argc, argv);
}
#else
int main(int argc, char **argv) { return run(argc, argv); }
#endif
