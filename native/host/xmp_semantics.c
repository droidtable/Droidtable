// SPDX-License-Identifier: GPL-3.0-or-later
#include "xmp_semantics.h"
#include <string.h>
#include <zlib.h>

#define DT "http://darktable.sf.net/"
#define RDF "http://www.w3.org/1999/02/22-rdf-syntax-ns#"
#define BLOB_LIMIT (16 * 1024 * 1024)

GBytes *dd_xmp_decode_blob(const xmlChar *text)
{
  if(!text) return NULL;
  const size_t length = xmlStrlen(text);
  if(length >= 4 && !strncmp((const char *)text, "gz", 2))
  {
    if(!g_ascii_isdigit(text[2]) || !g_ascii_isdigit(text[3])
       || (text[2] == '0' && text[3] == '0')) return NULL;
    const char *encoded = (const char *)text + 4;
    const size_t encoded_length = length - 4;
    if(!encoded_length || encoded_length % 4) return NULL;
    for(size_t i = 0; i < encoded_length; ++i)
      if(!g_ascii_isalnum(encoded[i]) && encoded[i] != '+' && encoded[i] != '/'
         && !(encoded[i] == '=' && i >= encoded_length - 2)) return NULL;
    gsize compressed_size;
    guchar *compressed = g_base64_decode(encoded, &compressed_size);
    guchar *decoded = g_malloc(BLOB_LIMIT + 1);
    z_stream stream = { 0 };
    stream.next_in = compressed;
    stream.avail_in = (uInt)compressed_size;
    stream.next_out = decoded;
    stream.avail_out = BLOB_LIMIT + 1;
    int status = inflateInit(&stream);
    if(status == Z_OK)
    {
      status = inflate(&stream, Z_FINISH);
      inflateEnd(&stream);
    }
    g_free(compressed);
    if(status != Z_STREAM_END || stream.avail_in || stream.total_out > BLOB_LIMIT)
    {
      g_free(decoded);
      return NULL;
    }
    return g_bytes_new_take(decoded, stream.total_out);
  }
  if(length % 2 || length / 2 > BLOB_LIMIT) return NULL;
  guchar *decoded = g_malloc(MAX(length / 2, 1));
  for(size_t i = 0; i < length / 2; ++i)
  {
    int high = g_ascii_xdigit_value(text[2 * i]);
    int low = g_ascii_xdigit_value(text[2 * i + 1]);
    if(high < 0 || low < 0) { g_free(decoded); return NULL; }
    decoded[i] = (high << 4) | low;
  }
  return g_bytes_new_take(decoded, length / 2);
}

static gboolean named(const xmlNode *node, const char *uri, const char *name)
{
  return node->ns && xmlStrEqual(node->ns->href, BAD_CAST uri)
         && xmlStrEqual(node->name, BAD_CAST name);
}

static void token(GString *out, const xmlChar *value)
{
  g_string_append_printf(out, "%zu:", value ? (size_t)xmlStrlen(value) : 0);
  if(value) g_string_append(out, (const char *)value);
}

static void name_token(GString *out, const xmlChar *name, xmlNs *ns)
{
  token(out, ns ? ns->href : NULL);
  token(out, name);
}

static gboolean blob_name(const xmlChar *name, xmlNs *ns)
{
  if(!ns || !xmlStrEqual(ns->href, BAD_CAST DT)) return FALSE;
  const char *names[] = { "params", "blendop_params", "mask_points", "mask_src",
                         "history_basic_hash", "history_auto_hash", "history_current_hash" };
  for(size_t i = 0; i < G_N_ELEMENTS(names); ++i)
    if(xmlStrEqual(name, BAD_CAST names[i])) return TRUE;
  return FALSE;
}

static gboolean value_token(GString *out, const xmlChar *name, xmlNs *ns, const xmlChar *value)
{
  if(!blob_name(name, ns)) { token(out, value); return TRUE; }
  GBytes *bytes = dd_xmp_decode_blob(value);
  if(!bytes) return FALSE;
  gsize size;
  const guchar *data = g_bytes_get_data(bytes, &size);
  char *hash = g_compute_checksum_for_data(G_CHECKSUM_SHA256, data, size);
  g_string_append_printf(out, "blob%zu:%s", size, hash);
  g_free(hash);
  g_bytes_unref(bytes);
  return TRUE;
}

static gint compare_strings(gconstpointer a, gconstpointer b)
{
  return strcmp(*(const char *const *)a, *(const char *const *)b);
}

static gboolean whitespace(const xmlChar *text)
{
  for(const xmlChar *p = text; p && *p; ++p)
    if(!g_ascii_isspace(*p)) return FALSE;
  return TRUE;
}

static gboolean model_node(xmlNode *node, GString *out, unsigned depth)
{
  if(depth > 64 || node->type != XML_ELEMENT_NODE) return FALSE;
  const gboolean description = named(node, RDF, "Description");
  const gboolean unordered = description || named(node, RDF, "RDF")
                             || named(node, RDF, "Bag") || named(node, RDF, "Alt");
  GPtrArray *attributes = g_ptr_array_new_with_free_func(g_free);
  GPtrArray *children = g_ptr_array_new_with_free_func(g_free);
  gboolean valid = TRUE, has_elements = FALSE;
  name_token(out, node->name, node->ns);
  for(xmlNode *child = node->children; child; child = child->next)
    if(child->type == XML_ELEMENT_NODE) has_elements = TRUE;
  for(xmlAttr *attr = node->properties; valid && attr; attr = attr->next)
  {
    GString *entry = g_string_new(NULL);
    name_token(entry, attr->name, attr->ns);
    xmlChar *value = xmlNodeListGetString(node->doc, attr->children, 1);
    valid = value_token(entry, attr->name, attr->ns, value);
    xmlFree(value);
    gboolean qualifier = attr->ns && (xmlStrEqual(attr->ns->href, BAD_CAST RDF)
        || xmlStrEqual(attr->ns->href, BAD_CAST "http://www.w3.org/XML/1998/namespace"));
    g_ptr_array_add(description && !qualifier ? children : attributes, g_string_free(entry, FALSE));
  }
  if(!has_elements && !description)
  {
    xmlChar *text = xmlNodeGetContent(node);
    valid = valid && value_token(out, node->name, node->ns, text);
    xmlFree(text);
  }
  for(xmlNode *child = node->children; valid && child; child = child->next)
  {
    if(child->type == XML_COMMENT_NODE || child->type == XML_PI_NODE) continue;
    if(child->type == XML_TEXT_NODE || child->type == XML_CDATA_SECTION_NODE)
    {
      if((has_elements || description) && !whitespace(child->content)) valid = FALSE;
      continue;
    }
    if(child->type != XML_ELEMENT_NODE) { valid = FALSE; break; }
    GString *entry = g_string_new(NULL);
    gboolean simple = description && !child->properties;
    for(xmlNode *nested = child->children; simple && nested; nested = nested->next)
      if(nested->type == XML_ELEMENT_NODE) simple = FALSE;
    if(simple)
    {
      name_token(entry, child->name, child->ns);
      xmlChar *value = xmlNodeGetContent(child);
      valid = value_token(entry, child->name, child->ns, value);
      xmlFree(value);
    }
    else valid = model_node(child, entry, depth + 1);
    g_ptr_array_add(children, g_string_free(entry, FALSE));
  }
  g_ptr_array_sort(attributes, compare_strings);
  if(unordered) g_ptr_array_sort(children, compare_strings);
  g_string_append_printf(out, "a%u[", attributes->len);
  for(guint i = 0; i < attributes->len; ++i) token(out, g_ptr_array_index(attributes, i));
  g_string_append_printf(out, "]c%u[", children->len);
  for(guint i = 0; i < children->len; ++i) token(out, g_ptr_array_index(children, i));
  g_string_append(out, "]");
  g_ptr_array_free(attributes, TRUE);
  g_ptr_array_free(children, TRUE);
  return valid;
}

char *dd_xmp_semantic_model(xmlDoc *document)
{
  if(!document || document->intSubset || document->extSubset) return NULL;
  GString *model = g_string_new(NULL);
  if(!xmlDocGetRootElement(document) || !model_node(xmlDocGetRootElement(document), model, 0))
  {
    g_string_free(model, TRUE);
    return NULL;
  }
  return g_string_free(model, FALSE);
}
