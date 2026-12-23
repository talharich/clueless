# Results

As of 24 December 2026. Every number is from real photos, and **the test photos have never been opened or scored**. There are only 5, too few to measure anything, so these scores come from cross-validation on the other 359 photos, by 88 people. No one's photos are used both to choose StreetCLIP's cut-off and to score it.

## Where it stands

| | Right | 95% range | Average over provinces |
| --- | --- | --- | --- |
| The full system's answers | 2 of 359 (1%) | 0 to 1% | 1% |
| Its best guess, first province | 79 of 359 (22%) | 16 to 28% | 39% |
| Its best guess, first three provinces | 82 of 359 (23%) | 17 to 30% | 40% |
| StreetCLIP alone, when sure enough | 75 of 95 (79%) | 68 to 87% | 76% |
| StreetCLIP alone, always answering | 200 of 359 (56%) | 48 to 63% | 69% |
| *Baseline: always say Punjab* | *174 of 359 (48%)* | | *14%* |

- **It rarely answers, and was right both times it did:** 2 locked, 0 partial, 307 "can't tell", 50 refused. Two answers are too few to call it accurate.
- **Both answers now name the city, and both are right:** Sargodha and Islamabad. Before 24 December a faulty rule stopped every answer at the province. Fixing it changed no other photo's answer. Only 2 cities have ever been answered, so this says little about how often a city will be right.
- **The main reason is missing sign readings.** Only 47 of the 359 photos (13%) had their signs read, because of free limits. Without signs there is no text or map evidence, so two kinds can't agree. Among those 47, 2 got an answer (4%).
- **Over all photos the best guess is below the baseline.** 248 photos have no best guess and count as wrong. Where there is one, it is right for 79 of 111 (71%).
- **"Probably X, not confirmed" is right for 77 of 109 photos (71%).** X is nearly always a province.
- **The "Orange Line train" clue is unreliable.** It pointed to Lahore for 20 photos, and 1 was in Lahore. It has not caused a wrong answer yet, but it could.
- **50 refusals (14%) is a lot** for photos of public places. The privacy check is too cautious.

## What failed, and what we learned

- **1 answer in 77.** On the first validation set the system answered 1 of 77 photos (1%), correctly. Its best guess had the right province for 31 of 77 (40%), while always saying Sindh got 42 (55%). *Asking for two kinds of evidence needs far more evidence per photo than we had.*
- **Our best early score was false.** A province classifier we trained got 54 of 77 (70%). But 57 of those 77 photos were by people whose photos were also in its training set. With people kept apart it got 54 of 235 (23%): it had learned the photographers, not the provinces. *We now split by person and always show the baseline.*
- **Skylines.** Matching the line of the hills to elevation data put the true spot in the best 1% of its district for 1 of 14 photos (7%). The pass mark was 5. *This simple version failed; the idea may still work.*
- **GeoCLIP.** This ready-made model got the province right for 167 of 356 photos (47%; always Punjab: 174). The right district was in its first five for 91 of 356 (26%), while naming the five most common districts got 156 (44%). *Not used.* StreetCLIP passed the same province test and is now in the system.
- **Layout search.** The idea was to search the map for, say, a canal beside a railway. We counted first: only 4 of 150 photos (3%) clearly show two such features. *Not built: the count showed it would rarely help.*

## What would help most

1. Read the signs on the other 312 photos.
2. More photographers outside Punjab: Azad Kashmir has 10 photos.
3. Check the 50 refusals by eye, and only then adjust the privacy check.
4. Make the "Orange Line train" clue stricter, or drop it.

StreetCLIP is licensed for non-commercial use only (CC BY-NC 4.0), so it must be replaced if Clueless is ever used commercially. Details of every measurement are in `docs/architecture.md`.
