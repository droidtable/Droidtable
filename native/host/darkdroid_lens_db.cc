// SPDX-License-Identifier: GPL-3.0-or-later
/* Lensfun database search behind dd_host_lens_defaults. Lensfun is a C++ API, so this lives in its own
 * translation unit; the search mirrors what src/iop/lens.cc reload_defaults() does: find the camera by
 * model, then its lenses by name, with the fixed-lens fallback (lower-case mount name means the camera
 * has a fixed lens, and the database then matches the empty lens name). */
#include <lensfun.h>

#include <cctype>
#include <cstring>

extern "C" int dd_lensfun_db_match(const char *db_directory, const char *camera, const char *lens_name)
{
  if(!db_directory || !camera || !lens_name) return -1;
  lfDatabase *db = new lfDatabase;
  if(!db->LoadDirectory(db_directory)) /* LoadDirectory returns true on success */
  {
    delete db;
    return -1;
  }
  int found = 0;
  const lfCamera **cameras = db->FindCamerasExt(NULL, camera, 0);
  if(cameras && cameras[0])
  {
    const lfLens **lenses = db->FindLenses(cameras[0], NULL, lens_name, 0);
    if((!lenses || !lenses[0]) && cameras[0]->Mount[0] && islower((unsigned char)cameras[0]->Mount[0]))
      lenses = db->FindLenses(cameras[0], NULL, "", 0);
    found = lenses && lenses[0] ? 1 : 0;
    if(lenses) lf_free(lenses);
  }
  if(cameras) lf_free(cameras);
  delete db;
  return found;
}
