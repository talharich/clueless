# More photos: what two open sources hold for Pakistan

Counted on 23 December 2026 from metadata only. No photo was downloaded for the set, and nothing here
is in the photo set yet.

Provinces come from our own district borders. "New" uploaders are names that are not in our set.
"Usable" is what is left under our limit of 10 photos per uploader. That limit matters more than the
totals: a few people took nearly everything.

## OSV-5M

| Province | Photos | Uploaders | New uploaders | Usable |
| --- | ---: | ---: | ---: | ---: |
| Azad Kashmir | 44 | 1 | 0 | 10 |
| Balochistan | 378 | 1 | 0 | 10 |
| Gilgit-Baltistan | 197 | 1 | 0 | 10 |
| Islamabad | 121 | 11 | 8 | 57 |
| Khyber Pakhtunkhwa | 1,601 | 5 | 2 | 33 |
| Punjab | 747 | 16 | 9 | 92 |
| Sindh | 62,276 | 14 | 9 | 86 |
| **All** | **65,364** | **42** | **28** | **244** |

- An uploader can appear in more than one province, so the uploader columns do not add up to the total,
  and neither does "usable" (244 is the limit applied once per person). Of the 244, 109 are by new
  uploaders.
- 62,060 of the photos (95%) are by one uploader. The photos come from 9,727 driving sequences.
- Another 18 photos are labelled Pakistan but fall outside our district borders, and are not counted.
- **Licence:** CC BY-SA 4.0. The photos are Mapillary's, so each one needs its uploader credited.
- **Download:** the metadata is 2.9 GB (train) and 116 MB (test). The photos come only as archives:
  246 GB (train, 98 files) and 9.4 GB (test, 5 files). The ids are Mapillary ids, so our Mapillary
  fetcher could probably get the 244 one by one, about 21 MB at our usual size. Not tried.
- **How sure the counts are:** the test metadata was read whole. The train file was read only where
  Pakistan's rows sit, as it is sorted by map square. Spot checks of 900 places found no Pakistan rows
  elsewhere, but a few could be missing from the counts.

## KartaView

| Province | Photos | Uploaders | Usable |
| --- | ---: | ---: | ---: |
| Azad Kashmir | 10,604 | 1 | 10 |
| Balochistan | 0 | 0 | 0 |
| Gilgit-Baltistan | 340 | 1 | 10 |
| Islamabad | 26,870 | 5 | 50 |
| Khyber Pakhtunkhwa | 110,489 | 12 | 113 |
| Punjab | 147,961 | 25 | 241 |
| Sindh | 152,230 | 18 | 169 |
| **All** | **448,494** | **47** | **450** |

- All 47 usernames are new to our set. The same person may use another name on Mapillary, which we
  cannot see from here.
- The photos come from 1,868 sequences. A sequence has one listed position, and all its photos are
  counted in that province, so a drive across a border is counted on one side only.
- **Licence:** CC BY-SA 4.0.
- **Download:** photos can be fetched one at a time. Seven sample photos were 110 to 682 KB (326 KB on
  average), or 61 to 182 KB (109 KB) in the smaller size. So 450 photos would be about 150 MB, or 50 MB
  small. One more sample failed with a server error.

## What it means for us

- KartaView adds the most new people: 47, against 28 in OSV-5M.
- Neither helps where we are weakest. For Balochistan, Azad Kashmir and Gilgit-Baltistan together,
  OSV-5M has no new uploader and KartaView has at most two. Those provinces need photos from people we ask
  (`docs/collecting-photos.md`).
- Both are mostly dashboard views of roads, like the Mapillary photos we already have.
