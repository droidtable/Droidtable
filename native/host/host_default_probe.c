// SPDX-License-Identifier: GPL-3.0-or-later
/* Proof tool for a RAW without a sidecar (Step 5 precondition): initializes the engine, opens the RAW with
 * sidecar = NULL, optionally applies one native module edit, writes the verified first sidecar and renders.
 *
 *   host-default-probe RESOURCES MODULES WORKSPACE RAW DIMENSION [EDIT_OPERATION PARAMS_FILE PRIORITY]...
 *
 * The edit group may be repeated: one native history item per group, in order. PRIORITY may carry a switch,
 * `0:on` or `0:off`, which also switches the module on or off with the edit (dd_host_set_module_state).
 * With the environment variable DD_PROBE_SIDECAR the RAW is opened with that sidecar instead of none.
 * With DD_PROBE_WORKFLOW the RAW is first opened and closed once with the startup workflow, then
 * dd_host_set_workflow switches to the given workflow  before the proof runs. * With DD_PROBE_PREVIEW=1 the probe also proves dd_host_render_preview: it writes sidecar-N.xmp and
 * preview-N.png before the edits (N = 0) and after each edit group (N = 1, 2, ...), then preview-repeat.png
 * without a change, and prints the time of each preview render.
 *
 * Outputs in WORKSPACE: sidecar.xmp (the first sidecar), render.png, and default-params.bin / default-params.bin.original
 * are not written here; derive edit params from sidecar.xmp with tools/prepare_host_edit_params.py. */
#include "darkdroid_host.h"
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
  return status == DD_OK;
}

static double now_ms(void)
{
  struct timespec time;
  timespec_get(&time, TIME_UTC);
  return time.tv_sec * 1000.0 + time.tv_nsec / 1e6;
}

/* Writes sidecar-N.xmp and preview-N.png (or preview-NAME.png) for the preview proof. */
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
  return report("preview", status, error);
}

static int run(int argc, char **argv)
{
  if(argc < 6 || (argc - 6) % 3 != 0)
  {
    fprintf(stderr, "usage: host-default-probe RESOURCES MODULES WORKSPACE RAW DIMENSION "
                    "[EDIT_OPERATION PARAMS_FILE PRIORITY]...\n");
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
  printf("history count=%u end=%u masks=%u order=%u editable=%u\n", history.history_count, history.history_end,
         history.mask_history_count, history.iop_order_version, history.editable_modules);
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
  const char *preview_mode = getenv("DD_PROBE_PREVIEW");
  const int previews = preview_mode && !strcmp(preview_mode, "1");
  if(previews && !preview_step(image, argv[3], "0", dimension, 1, &error)) goto close;
  for(int i = 6; i < argc; i += 3)
  {
    uint8_t *params = NULL;
    uint32_t size = 0;
    if(!read_file(argv[i + 1], &params, &size)) { fprintf(stderr, "cannot read params\n"); goto close; }
    char *end = NULL;
    const int32_t priority = (int32_t)strtol(argv[i + 2], &end, 10);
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
    if(enabled >= 0)
      status = dd_host_set_module_state(image, argv[i], priority, params, size, enabled, label, &error);
    else
      status = dd_host_set_module_params(image, argv[i], priority, params, size, label, &error);
    free(params);
    if(!report("edit", status, &error)) goto close;
    char name[16];
    snprintf(name, sizeof(name), "%d", (i - 6) / 3 + 1);
    if(previews && !preview_step(image, argv[3], name, dimension, 1, &error)) goto close;
  }
  if(previews && !preview_step(image, argv[3], "repeat", dimension, 0, &error)) goto close;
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
