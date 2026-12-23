# Demo script

**The six photos are examples picked to show different behaviour, not results.** Say so at the start.

## Before you start

1. The internet can be off: the signs were read beforehand and are stored in `data/demo/`.
2. In the project folder, run `powershell -ExecutionPolicy Bypass -File scripts\demo.ps1`.
3. Wait about a minute. It tries all six photos, then opens the page. Leave that window open; pressing Enter in it stops the demo.

**To try other photos,** add `-Live` to the command. Then drop any photo on the page and press the red button. This needs the internet and the key in `model-server/.env`, and the photo is sent to Google Gemini to read its signs, so only use photos you may share. Without `-Live`, a dropped photo still gets an answer, but its signs are not read.

**Opening line:** "Clueless works out where in Pakistan a photo was taken. It collects three kinds of evidence: text on signs, how the place looks, and the map. It only answers when two of them agree."

## The photos

Click a photo in the top row. The answer takes up to 10 seconds; the true place is shown with it.

| Click | What happens | What to say |
| --- | --- | --- |
| **1. Shopping mall** | Locked: Sargodha | "It read the phone code 048 and found Mall of Sargodha on the map. Two different signs, so two votes, and both say Sargodha. The red X is the city; the brown pin is the mall itself." |
| **2. Hospital sign** | Locked: Islamabad | "The place looks like Islamabad, and the hospital's name is on the map there. They agree on the capital territory, and Islamabad is the only city in it. The pin shows the hospital; the photo may be nearby." |
| **3. Election posters** | Unknown: "Probably Islamabad or Rawalpindi, not confirmed" | "It read 051, but Rawalpindi and Islamabad share that code. The look of the street was not clear enough to count, so nothing agrees. It is Rawalpindi. One code can't settle it, so we don't call it an answer." |
| **4. Building at night** | Refused | "It refuses photos that look like a private home. This is really an office building. We would rather refuse too often than find someone's house." |
| **5. Road sign in Urdu** | Unknown: "Probably Layyah, not confirmed" | "The sign says Layyah, and that is right. But a sign can name another town, and one kind of evidence is not enough." |
| **6. Mountains** | Unknown: "Probably Azad Kashmir, not confirmed" | "There is no text at all. The look alone points to Azad Kashmir, which is right, but it is still one vote." |

For any photo, point at **Votes**, then **Clues**, then **Rules that fired**: every step can be checked.

**If they ask how accurate it is:** "It rarely answers yet: 2 of 359 photos, both right. Only 47 of those photos had their signs read." The rest is in `docs/results.md`.

## If something goes wrong

- **No map picture:** the internet is off. Everything else still works; the pin's sentence is still there.
- **A dropped photo gets a warning about signs:** start with `-Live`, or the sign reader is busy: wait a minute and try again.
- **The page doesn't open:** go to `http://127.0.0.1:8080/`.
- **"Port is used":** add `-Port 8090` or `-ModelPort 8770` to the command, as the message says.
- **A photo fails or hangs:** click it again, or run the command again.
- **Nothing works:** show the pictures in `data/demo/screenshots/` and use the same words.
