// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef DARKDROID_XMP_SEMANTICS_H
#define DARKDROID_XMP_SEMANTICS_H

#include <glib.h>
#include <libxml/tree.h>

/* NULL means unsupported/malformed RDF, never an equal or empty model. */
char *dd_xmp_semantic_model(xmlDoc *document);
GBytes *dd_xmp_decode_blob(const xmlChar *text);

#endif
