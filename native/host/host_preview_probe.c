// SPDX-License-Identifier: GPL-3.0-or-later
/* Proof tool for dd_host_embedded_preview (issue #5): initializes the engine, writes RAW's embedded preview to
 * WORKSPACE/preview.jpg and prints its size and orientation; no image is opened.
 *
 *   host-preview-probe RESOURCES MODULES WORKSPACE RAW
 *
 * Exit code 0 only when the preview was written. */
#include "droidtable_host.h"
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
  if(argc != 5)
  {
    fprintf(stderr, "usage: host-preview-probe RESOURCES MODULES WORKSPACE RAW\n");
    return 2;
  }
  char config[4096], cache[4096], temporary[4096], output[4096];
  if(strlen(argv[3]) > 4000) return 2;
  snprintf(config, sizeof(config), "%s/config", argv[3]);
  snprintf(cache, sizeof(cache), "%s/cache", argv[3]);
  snprintf(temporary, sizeof(temporary), "%s/tmp", argv[3]);
  snprintf(output, sizeof(output), "%s/preview.jpg", argv[3]);

  dd_host_options options = { config, cache, temporary, argv[1], argv[2] };
  dd_error error = { 0 };
  int failed = 1;
  if(!report("initialize", dd_host_initialize(&options, &error), &error)) return 1;
  int32_t orientation = -1;
  if(report("preview", dd_host_embedded_preview(argv[4], output, &orientation, &error), &error))
  {
    printf("orientation=%d\n", (int)orientation);
    failed = 0;
  }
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
