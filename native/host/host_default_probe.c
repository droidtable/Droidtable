// SPDX-License-Identifier: GPL-3.0-or-later
/* Proof tool for a RAW without a sidecar (Step 5 precondition): initializes the engine, opens the RAW with
 * sidecar = NULL, optionally applies one native module edit, writes the verified first sidecar and renders.
 *
 *   host-default-probe RESOURCES MODULES WORKSPACE RAW DIMENSION [EDIT_OPERATION PARAMS_FILE PRIORITY]...
 *
 * The edit group may be repeated: one native history item per group, in order. PRIORITY may carry a switch,
 * `0:on` or `0:off`, which also switches the module on or off with the edit (dd_host_set_module_state).
 * With the environment variable DD_PROBE_SIDECAR the RAW is opened with that sidecar instead of none.
 *
 * Outputs in WORKSPACE: sidecar.xmp (the first sidecar), render.png, and default-params.bin / default-params.bin.original
 * are not written here; derive edit params from sidecar.xmp with tools/prepare_host_edit_params.py. */
#include "darkdroid_host.h"
#include <errno.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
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
  const char *sidecar_path = getenv("DD_PROBE_SIDECAR");
  if(!report("open", dd_host_open(argv[4], sidecar_path && *sidecar_path ? sidecar_path : NULL, &image, &error), &error))
    goto shutdown;
  dd_history_report history;
  if(!report("report", dd_host_get_history_report(image, &history, &error), &error)) goto close;
  printf("history count=%u end=%u masks=%u order=%u editable=%u\n", history.history_count, history.history_end,
         history.mask_history_count, history.iop_order_version, history.editable_modules);
  for(int i = 6; i < argc; i += 3)
  {
    uint8_t *params = NULL;
    uint32_t size = 0;
    if(!read_file(argv[i + 1], &params, &size)) { fprintf(stderr, "cannot read params\n"); goto close; }
    char *end = NULL;
    const int32_t priority = (int32_t)strtol(argv[i + 2], &end, 10);
    dd_status status;
    if(end && (!strcmp(end, ":on") || !strcmp(end, ":off")))
      status = dd_host_set_module_state(image, argv[i], priority, params, size, !strcmp(end, ":on"), &error);
    else
      status = dd_host_set_module_params(image, argv[i], priority, params, size, &error);
    free(params);
    if(!report("edit", status, &error)) goto close;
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
