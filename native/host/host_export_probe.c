// SPDX-License-Identifier: GPL-3.0-or-later
/* Proof tool for dd_host_export: initializes the engine, opens RAW (with DD_PROBE_SIDECAR if set), exports once to
 * WORKSPACE/export.out and prints the expanded name.
 *
 *   host-export-probe RESOURCES MODULES WORKSPACE RAW FORMAT MAX_WIDTH MAX_HEIGHT HQ UPSCALE ICC_TYPE ICC_INTENT
 *                     PATTERN [KEY=VALUE]...
 *
 * KEY=VALUE are format settings (keys relative to plugins/imageio/format/FORMAT/). DD_PROBE_SCALE=<factor> switches
 * to scaling mode. Exit code 0 only when the export succeeded. */
#include "darkdroid_host.h"
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef _WIN32
#include <windows.h>
#endif

static int report(const char *step, dd_status status, const dd_error *error)
{
  printf("%s status=%d stage=%d native=%d message=%s\n", step, status, error->stage, error->native_code,
         status == DD_OK ? "ok" : error->message);
  return status == DD_OK;
}

static int run(int argc, char **argv)
{
  if(argc < 13 || argc > 13 + 16)
  {
    fprintf(stderr, "usage: host-export-probe RESOURCES MODULES WORKSPACE RAW FORMAT MAX_WIDTH MAX_HEIGHT HQ UPSCALE "
                    "ICC_TYPE ICC_INTENT PATTERN [KEY=VALUE]...\n");
    return 2;
  }
  char config[4096], cache[4096], temporary[4096], output[4096], name[4096];
  if(strlen(argv[3]) > 4000) return 2;
  snprintf(config, sizeof(config), "%s/config", argv[3]);
  snprintf(cache, sizeof(cache), "%s/cache", argv[3]);
  snprintf(temporary, sizeof(temporary), "%s/tmp", argv[3]);
  snprintf(output, sizeof(output), "%s/export.out", argv[3]);

  dd_export_setting settings[16];
  uint32_t count = 0;
  for(int i = 13; i < argc; ++i)
  {
    char *separator = strchr(argv[i], '=');
    if(!separator) return 2;
    *separator = '\0';
    settings[count].key = argv[i];
    settings[count].value = separator + 1;
    count++;
  }
  const char *scale = getenv("DD_PROBE_SCALE");
  dd_export_options export_options = {
    .struct_size = sizeof(dd_export_options),
    .format = argv[5],
    .settings = settings,
    .setting_count = count,
    .max_width = (uint32_t)strtoul(argv[6], NULL, 10),
    .max_height = (uint32_t)strtoul(argv[7], NULL, 10),
    .is_scaling = scale && *scale,
    .scale_factor = scale && *scale ? strtod(scale, NULL) : 1.0,
    .high_quality = atoi(argv[8]),
    .upscale = atoi(argv[9]),
    .icc_type = atoi(argv[10]),
    .icc_intent = atoi(argv[11]),
    .pattern = argv[12],
  };

  dd_host_options options = { config, cache, temporary, argv[1], argv[2] };
  dd_error error = { 0 };
  dd_image_handle image = 0;
  int failed = 1;
  if(!report("initialize", dd_host_initialize(&options, &error), &error)) return 1;
  const char *sidecar = getenv("DD_PROBE_SIDECAR");
  if(!report("open", dd_host_open(argv[4], sidecar && *sidecar ? sidecar : NULL, &image, &error), &error))
    goto shutdown;
  if(!report("export", dd_host_export(image, output, &export_options, name, sizeof(name), &error), &error))
    goto close;
  printf("name=%s\n", name);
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
