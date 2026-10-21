// SPDX-License-Identifier: GPL-3.0-or-later
#include "darkdroid_host.h"

#include <glib/gstdio.h>
#include <json-glib/json-glib.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#ifdef _WIN32
#include <windows.h>
#endif

#define DD_WORKER_PROTOCOL_VERSION 1
#define DD_WORKER_REQUEST_LIMIT (64 * 1024)
#define DD_WORKER_PATH_LIMIT 4096
#define DD_WORKER_ID_LIMIT 64

typedef struct dd_request
{
  char *request_id;
  char *config_directory;
  char *cache_directory;
  char *temporary_directory;
  char *resource_directory;
  char *module_directory;
  char *raw_path;
  char *sidecar_path;
  char *output_path;
  uint32_t max_dimension;
} dd_request;

static void request_clear(dd_request *request)
{
  g_free(request->request_id);
  g_free(request->config_directory);
  g_free(request->cache_directory);
  g_free(request->temporary_directory);
  g_free(request->resource_directory);
  g_free(request->module_directory);
  g_free(request->raw_path);
  g_free(request->sidecar_path);
  g_free(request->output_path);
  memset(request, 0, sizeof(*request));
}

static gboolean valid_identifier(const char *text)
{
  if(!text || !*text || strlen(text) > DD_WORKER_ID_LIMIT) return FALSE;
  for(const unsigned char *p = (const unsigned char *)text; *p; ++p)
    if(!g_ascii_isalnum(*p) && *p != '-' && *p != '_')
      return FALSE;
  return TRUE;
}

static gboolean read_string(JsonObject *object, const char *key, char **value)
{
  if(!json_object_has_member(object, key)) return FALSE;
  JsonNode *node = json_object_get_member(object, key);
  if(!JSON_NODE_HOLDS_VALUE(node) || json_node_get_value_type(node) != G_TYPE_STRING)
    return FALSE;
  const char *text = json_node_get_string(node);
  if(!text || !g_utf8_validate(text, -1, NULL) || strlen(text) >= DD_WORKER_PATH_LIMIT)
    return FALSE;
  *value = g_strdup(text);
  return TRUE;
}

static gboolean read_request(const char *path, dd_request *request, char **failure)
{
  GStatBuf stat;
  if(!path || !g_path_is_absolute(path) || strlen(path) >= DD_WORKER_PATH_LIMIT
     || g_stat(path, &stat) || !S_ISREG(stat.st_mode)
     || stat.st_size <= 0 || stat.st_size > DD_WORKER_REQUEST_LIMIT)
  {
    *failure = g_strdup("Request file must be a readable regular file under 64 KiB");
    return FALSE;
  }

  JsonParser *parser = json_parser_new();
  GError *error = NULL;
  if(!json_parser_load_from_file(parser, path, &error))
  {
    *failure = g_strdup_printf("Cannot parse worker request: %s",
                               error ? error->message : "invalid JSON");
    g_clear_error(&error);
    g_object_unref(parser);
    return FALSE;
  }
  JsonNode *root = json_parser_get_root(parser);
  if(!root || !JSON_NODE_HOLDS_OBJECT(root))
  {
    *failure = g_strdup("Worker request root must be a JSON object");
    g_object_unref(parser);
    return FALSE;
  }
  JsonObject *object = json_node_get_object(root);
  gboolean valid = json_object_has_member(object, "protocolVersion")
                   && JSON_NODE_HOLDS_VALUE(json_object_get_member(object, "protocolVersion"))
                   && json_node_get_value_type(json_object_get_member(object, "protocolVersion"))
                        == G_TYPE_INT64
                   && json_node_get_int(json_object_get_member(object, "protocolVersion"))
                        == DD_WORKER_PROTOCOL_VERSION;
  if(valid) valid = read_string(object, "requestId", &request->request_id)
                    && valid_identifier(request->request_id);
  if(valid) valid = read_string(object, "configDirectory", &request->config_directory);
  if(valid) valid = read_string(object, "cacheDirectory", &request->cache_directory);
  if(valid) valid = read_string(object, "temporaryDirectory", &request->temporary_directory);
  if(valid) valid = read_string(object, "resourceDirectory", &request->resource_directory);
  if(valid) valid = read_string(object, "moduleDirectory", &request->module_directory);
  if(valid) valid = read_string(object, "rawPath", &request->raw_path);
  if(valid) valid = read_string(object, "sidecarPath", &request->sidecar_path);
  if(valid) valid = read_string(object, "outputPath", &request->output_path);
  if(valid)
  {
    JsonNode *node = json_object_get_member(object, "maxDimension");
    valid = node && JSON_NODE_HOLDS_VALUE(node)
            && json_node_get_value_type(node) == G_TYPE_INT64;
    if(valid)
    {
      gint64 dimension = json_node_get_int(node);
      valid = dimension >= 0 && dimension <= 32768;
      if(valid) request->max_dimension = (uint32_t)dimension;
    }
  }
  if(valid)
  {
    char *paths[] = {
      request->config_directory, request->cache_directory, request->temporary_directory,
      request->resource_directory, request->module_directory, request->raw_path,
      request->sidecar_path, request->output_path
    };
    for(size_t i = 0; i < G_N_ELEMENTS(paths); ++i)
      if(!g_path_is_absolute(paths[i]))
      {
        valid = FALSE;
        break;
      }
  }
  if(!valid)
    *failure = g_strdup("Worker request has an unsupported version or invalid/missing field");
  g_object_unref(parser);
  return valid;
}

static gboolean write_response(const char *path,
                               const char *request_id,
                               const char *outcome,
                               dd_status status,
                               const dd_error *error,
                               dd_status cleanup_status,
                               const dd_error *cleanup_error,
                               const char *output_path)
{
  JsonBuilder *builder = json_builder_new();
  json_builder_begin_object(builder);
  json_builder_set_member_name(builder, "protocolVersion");
  json_builder_add_int_value(builder, DD_WORKER_PROTOCOL_VERSION);
  json_builder_set_member_name(builder, "requestId");
  json_builder_add_string_value(builder, request_id ? request_id : "");
  json_builder_set_member_name(builder, "outcome");
  json_builder_add_string_value(builder, outcome);
  json_builder_set_member_name(builder, "status");
  json_builder_add_int_value(builder, status);
  json_builder_set_member_name(builder, "stage");
  json_builder_add_int_value(builder, error ? error->stage : DD_STAGE_NONE);
  json_builder_set_member_name(builder, "nativeCode");
  json_builder_add_int_value(builder, error ? error->native_code : 0);
  json_builder_set_member_name(builder, "message");
  json_builder_add_string_value(builder, error ? error->message : "");
  json_builder_set_member_name(builder, "cleanupStatus");
  json_builder_add_int_value(builder, cleanup_status);
  json_builder_set_member_name(builder, "cleanupMessage");
  json_builder_add_string_value(builder, cleanup_error ? cleanup_error->message : "");
  json_builder_set_member_name(builder, "outputPath");
  json_builder_add_string_value(builder, output_path ? output_path : "");
  json_builder_end_object(builder);

  JsonGenerator *generator = json_generator_new();
  JsonNode *root = json_builder_get_root(builder);
  json_generator_set_root(generator, root);
  json_generator_set_pretty(generator, TRUE);
  GError *io_error = NULL;
  gboolean written = json_generator_to_file(generator, path, &io_error);
  if(!written)
    g_printerr("Cannot write worker response: %s\n",
               io_error ? io_error->message : "unknown I/O error");
  g_clear_error(&io_error);
  json_node_free(root);
  g_object_unref(generator);
  g_object_unref(builder);
  return written;
}

static int execute_request(const char *request_path, const char *response_path)
{
  dd_request request = { 0 };
  char *request_failure = NULL;
  if(!response_path || !g_path_is_absolute(response_path)
     || strlen(response_path) >= DD_WORKER_PATH_LIMIT)
  {
    g_printerr("Response path must be absolute and under 4096 bytes\n");
    return 64;
  }
  if(!read_request(request_path, &request, &request_failure))
  {
    dd_error invalid = { .code = DD_INVALID_ARGUMENT };
    g_strlcpy(invalid.message, request_failure ? request_failure : "Invalid request",
              sizeof(invalid.message));
    gboolean written = write_response(response_path, request.request_id, "invalid-request",
                                      DD_INVALID_ARGUMENT, &invalid, DD_OK, NULL, NULL);
    g_free(request_failure);
    request_clear(&request);
    return written ? 0 : 74;
  }

  dd_host_options options = {
    .config_directory = request.config_directory,
    .cache_directory = request.cache_directory,
    .temporary_directory = request.temporary_directory,
    .resource_directory = request.resource_directory,
    .module_directory = request.module_directory
  };
  dd_error error = { 0 }, cleanup_error = { 0 };
  dd_status status = dd_host_initialize(&options, &error);
  dd_status cleanup_status = DD_OK;
  gboolean initialized = status == DD_OK;
  dd_image_handle image = 0;
  const char *outcome = "completed";
  if(status == DD_OK)
    status = dd_host_open(request.raw_path, request.sidecar_path, &image, &error);
  if(status == DD_OK)
    status = dd_host_render(image, request.output_path, request.max_dimension, &error);
  if(image)
    cleanup_status = dd_host_close(image, &cleanup_error);
  if(initialized)
  {
    dd_error shutdown_error = { 0 };
    dd_status shutdown_status = dd_host_shutdown(&shutdown_error);
    if(cleanup_status == DD_OK && shutdown_status != DD_OK)
    {
      cleanup_status = shutdown_status;
      cleanup_error = shutdown_error;
    }
  }
  gboolean written = write_response(response_path, request.request_id, outcome,
                                    status, &error, cleanup_status, &cleanup_error,
                                    request.output_path);
  request_clear(&request);
  return written ? 0 : 74;
}

#ifdef _WIN32
int wmain(int argc, wchar_t **wide)
{
  if(argc != 5 || wcscmp(wide[1], L"--request") || wcscmp(wide[3], L"--result"))
  {
    fwprintf(stderr, L"usage: darkdroid_host_worker.exe --request FILE --result FILE\n");
    return 64;
  }
  char *paths[2] = { 0 };
  wchar_t *wide_paths[] = { wide[2], wide[4] };
  for(int i = 0; i < 2; ++i)
  {
    int length = WideCharToMultiByte(CP_UTF8, 0, wide_paths[i], -1, NULL, 0, NULL, NULL);
    if(length <= 0) return 64;
    paths[i] = g_malloc(length);
    if(!WideCharToMultiByte(CP_UTF8, 0, wide_paths[i], -1, paths[i], length, NULL, NULL))
    {
      g_free(paths[0]);
      g_free(paths[1]);
      return 64;
    }
  }
  int result = execute_request(paths[0], paths[1]);
  g_free(paths[0]);
  g_free(paths[1]);
  return result;
}
#else
int main(int argc, char **argv)
{
  if(argc != 5 || strcmp(argv[1], "--request") || strcmp(argv[3], "--result"))
  {
    fprintf(stderr, "usage: darkdroid_host_worker --request FILE --result FILE\n");
    return 64;
  }
  return execute_request(argv[2], argv[4]);
}
#endif
