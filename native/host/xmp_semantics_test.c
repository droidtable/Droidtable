// SPDX-License-Identifier: GPL-3.0-or-later
#include "xmp_semantics.h"
#include <libxml/parser.h>
#include <stdio.h>
#include <string.h>
#include <zlib.h>

static char *model(const char *body)
{
  char *xml = g_strdup_printf(
      "<x:xmpmeta xmlns:x='adobe:ns:meta/' xmlns:r='http://www.w3.org/1999/02/22-rdf-syntax-ns#'"
      " xmlns:d='http://darktable.sf.net/' xmlns:m='urn:metadata'>"
      "<r:RDF><r:Description d:xmp_version='5'>%s</r:Description></r:RDF></x:xmpmeta>", body);
  xmlDoc *doc = xmlReadMemory(xml, strlen(xml), "test", NULL, XML_PARSE_NONET);
  char *result = dd_xmp_semantic_model(doc);
  xmlFreeDoc(doc);
  g_free(xml);
  return result;
}

static void equivalent(const char *left, const char *right, gboolean equal)
{
  char *a = model(left), *b = model(right);
  g_assert_nonnull(a);
  g_assert_nonnull(b);
  g_assert_cmpint(strcmp(a, b) == 0, ==, equal);
  g_free(a);
  g_free(b);
}

int main(void)
{
  equivalent("<m:a>one</m:a><m:b>two</m:b>", "\n<m:b>two</m:b>\n<m:a>one</m:a>", TRUE);
  equivalent("<m:a>one</m:a>", "<m:a>two</m:a>", FALSE);
  equivalent("<m:a>one</m:a>", "", FALSE);
  equivalent("<m:p><r:Description m:a='one'/></m:p>",
             "<m:p><r:Description><m:a>one</m:a></r:Description></m:p>", TRUE);
  equivalent("<m:a xmlns:z='urn:metadata'><z:b>one</z:b></m:a>",
             "<m:a><m:b>one</m:b></m:a>", TRUE);
  equivalent("<m:a><r:Bag><r:li>a</r:li><r:li>b</r:li></r:Bag></m:a>",
             "<m:a><r:Bag><r:li>b</r:li><r:li>a</r:li></r:Bag></m:a>", TRUE);
  equivalent("<m:a><r:Seq><r:li>a</r:li><r:li>b</r:li></r:Seq></m:a>",
             "<m:a><r:Seq><r:li>b</r:li><r:li>a</r:li></r:Seq></m:a>", FALSE);
  equivalent("<m:a><r:Alt><r:li xml:lang='en'>a</r:li></r:Alt></m:a>",
             "<m:a><r:Alt><r:li xml:lang='de'>a</r:li></r:Alt></m:a>", FALSE);
  equivalent("<d:mask_points>0011aa</d:mask_points>",
             "<d:mask_points>0011AA</d:mask_points>", TRUE);
  equivalent("<d:mask_src>0011aa</d:mask_src>",
             "<d:mask_src>0011ab</d:mask_src>", FALSE);
  char *invalid = model("<d:mask_points>invalid</d:mask_points>");
  g_assert_null(invalid);
  GBytes *bytes = dd_xmp_decode_blob(BAD_CAST "gz00eA==");
  g_assert_null(bytes);
  const guchar payload[] = { 0, 17, 170 };
  guchar compressed[64];
  uLongf compressed_size = sizeof(compressed);
  g_assert_cmpint(compress(compressed, &compressed_size, payload, sizeof(payload)), ==, Z_OK);
  char *base64 = g_base64_encode(compressed, compressed_size);
  char *encoded = g_strdup_printf("gz09%s", base64);
  bytes = dd_xmp_decode_blob(BAD_CAST encoded);
  g_assert_nonnull(bytes);
  g_assert_cmpmem(g_bytes_get_data(bytes, NULL), g_bytes_get_size(bytes), payload, sizeof(payload));
  g_bytes_unref(bytes);
  char *body = g_strdup_printf("<d:mask_points>%s</d:mask_points>", encoded);
  equivalent(body, "<d:mask_points>0011aa</d:mask_points>", TRUE);
  g_free(body);
  g_free(base64);
  g_free(encoded);
  bytes = dd_xmp_decode_blob(BAD_CAST "gz09not-base64!");
  g_assert_null(bytes);
  const size_t oversized_length = 16 * 1024 * 1024 + 1;
  guchar *oversized = g_malloc0(oversized_length);
  compressed_size = compressBound(oversized_length);
  guchar *compressed_large = g_malloc(compressed_size);
  g_assert_cmpint(compress(compressed_large, &compressed_size, oversized, oversized_length), ==, Z_OK);
  base64 = g_base64_encode(compressed_large, compressed_size);
  encoded = g_strdup_printf("gz09%s", base64);
  bytes = dd_xmp_decode_blob(BAD_CAST encoded);
  g_assert_null(bytes);
  g_free(encoded);
  g_free(base64);
  g_free(compressed_large);
  g_free(oversized);
  puts("Native XMP semantic tests passed");
  return 0;
}
