// SPDX-License-Identifier: GPL-3.0-or-later
/* Orientation lookup behind dd_host_embedded_preview (issue #5). Exiv2 is a C++ API, so this lives in its own
 * translation unit. The tags and their order are those of _exif_decode_exif_data ("Read image orientation") in
 * darktable's src/common/exif.cc: Exif.Image.Orientation, else Exif.PanasonicRaw.Orientation, and
 * Exif.Thumbnail.Orientation when the thumbnail IFD holds the raw CFA data (PhotometricInterpretation 32803, e.g.
 * Sinar backs). The caller holds darktable's exiv2 lock. */
#include <exiv2/exiv2.hpp>

#include <cstdint>
#include <string>

#if EXIV2_TEST_VERSION(0, 28, 0)
#define DD_EXIV2_INT(pos) ((pos)->toInt64())
#else
#define DD_EXIV2_INT(pos) ((pos)->toLong())
#endif

static bool find_tag(Exiv2::ExifData &data, Exiv2::ExifData::const_iterator *pos, const char *key)
{
  try
  {
    return (*pos = data.findKey(Exiv2::ExifKey(key))) != data.end() && (*pos)->size();
  }
  catch(const std::exception &)
  {
    return false;
  }
}

/* The EXIF orientation (1..8) darktable reads for [path]; an out-of-range value counts as 1 (darktable's
 * dt_image_orientation_to_flip_bits maps it to "no rotation"); 0 when the file has no orientation tag or cannot be
 * read. */
extern "C" int dd_exif_orientation(const char *path)
{
  if(!path) return 0;
  try
  {
    auto image = Exiv2::ImageFactory::open(std::string(path));
    if(!image.get()) return 0;
    image->readMetadata();
    Exiv2::ExifData &data = image->exifData();
    Exiv2::ExifData::const_iterator pos;
    int64_t value = 0;
    bool found = false;
    if(find_tag(data, &pos, "Exif.Image.Orientation"))
      value = DD_EXIV2_INT(pos), found = true;
    else if(find_tag(data, &pos, "Exif.PanasonicRaw.Orientation"))
      value = DD_EXIV2_INT(pos), found = true;
    if(find_tag(data, &pos, "Exif.Thumbnail.PhotometricInterpretation") && DD_EXIV2_INT(pos) == 32803
       && find_tag(data, &pos, "Exif.Thumbnail.Orientation"))
      value = DD_EXIV2_INT(pos), found = true;
    if(!found) return 0;
    return value >= 1 && value <= 8 ? (int)value : 1;
  }
  catch(const std::exception &)
  {
    return 0;
  }
}
