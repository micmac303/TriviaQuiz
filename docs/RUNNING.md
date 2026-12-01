# Running TriviaQuiz

Prompt to give the user:
Read docs/RUNNING.md for the theme format. Make a theme about <TOPIC> with
10 easy, 10 medium and 10 hard questions, each with 3 wrong answers. Make sure
each has only one right answer and fact-check any you're unsure of. Save it as
a .json file in themes/. Don't show me the questions or answers, don't change
any other files and don't commit.

## 1. Start the app

You need Java 21. If your default Java is older, point `JAVA_HOME` at a Java 21 install. The one
bundled with IntelliJ IDEA Ultimate works.

In PowerShell, from the project folder:

```powershell
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA Ultimate\jbr"
.\gradlew.bat bootRun
```

It's ready when the log says `Started TriviaQuizApplication`. Gradle keeps showing a progress bar
below 100% while the app runs, which is normal. Press Ctrl+C to stop it.

`JAVA_HOME` set this way only lasts for that PowerShell window.

Open <http://localhost:8080>. The home page needs internet, because it loads categories from Open
Trivia DB. Theme Party itself doesn't, so you can also go straight to
<http://localhost:8080/party/host>.

## 2. Add a theme

Theme Party needs at least one theme. Each `.json` file in `themes/` is one theme. To try it out,
save this as `themes/space.json`:

```json
{
  "theme": "Space",
  "questions": [
    {
      "difficulty": "easy",
      "question": "Which planet is known as the Red Planet?",
      "correct_answer": "Mars",
      "incorrect_answers": ["Venus", "Jupiter", "Mercury"],
      "explanation": "Iron oxide, or rust, in its soil makes Mars look red."
    },
    {
      "difficulty": "easy",
      "question": "Which star is closest to Earth?",
      "correct_answer": "The Sun",
      "incorrect_answers": ["Sirius", "Proxima Centauri", "Polaris"],
      "explanation": "The Sun is a star, about 150 million km from Earth."
    },
    {
      "difficulty": "medium",
      "question": "Which planet in the Solar System has the shortest day?",
      "correct_answer": "Jupiter",
      "incorrect_answers": ["Earth", "Saturn", "Neptune"],
      "explanation": "Jupiter spins once in just under 10 hours."
    },
    {
      "difficulty": "medium",
      "question": "What is the largest moon in the Solar System?",
      "correct_answer": "Ganymede",
      "incorrect_answers": ["Titan", "Callisto", "The Moon"],
      "explanation": "Jupiter's moon Ganymede is even wider than the planet Mercury."
    },
    {
      "difficulty": "hard",
      "question": "Which planet does the moon Triton orbit?",
      "correct_answer": "Neptune",
      "incorrect_answers": ["Uranus", "Saturn", "Jupiter"],
      "explanation": "Triton is Neptune's largest moon, and orbits against the planet's spin."
    },
    {
      "difficulty": "hard",
      "question": "Which lander made the first soft landing on a comet?",
      "correct_answer": "Philae",
      "incorrect_answers": ["Huygens", "Beagle 2", "Schiaparelli"],
      "explanation": "Philae, released by Rosetta, landed on comet 67P in November 2014."
    }
  ]
}
```

For your own themes:

- Include at least 2 `easy`, 2 `medium` and 2 `hard` questions, with those words in lowercase.
- Give every question all five fields. Leave out `used`: the app adds `"used": true` after a question
  has been answered, and **Reset used questions** on the host page removes it again.
- Don't repeat a question in a file, or an answer within a question.
- New and edited files don't need a restart. Click **Refresh themes** on the host page.
- Broken files are skipped, and the host page says why.
- **Remove** on the host page takes a theme out by moving it to `themes/removed/`. Move the file
  back into `themes/` to restore it.
- **Download all themes** and **Upload** on the host page copy themes in and out as files (one
  `.json`, several, or a `.zip`). An upload replaces a theme with the same file name.
- **Make a theme** writes a whole theme for you with AI. See [Make themes with AI](#6-make-themes-with-ai).

Remove, Reset, Download, Upload and Make a theme only show on the computer running the app, or in a
browser signed in with the host password (see section 5).

## 3. Play Theme Party

1. On the computer, open <http://localhost:8080/party/host>.
2. On each phone, on the same Wi-Fi, open the address shown on that page and enter a name (for
   players elsewhere, see [Play online with Cloudflare](#4-play-online-with-cloudflare)). You need
   at least 2 players, and nobody can join after the start.
3. Choose how many rounds of each difficulty (0 to 20) and whether to tick **Random themes**
   and **Time limit**, then click **Start game**. They are locked until the next game.
4. The default is 3 rounds: 1 easy, 1 medium, then 1 hard. With 10 players that is about 15 minutes. Rounds always go from easiest to
   hardest. In each round every player takes one turn.
5. On your turn you pick a theme (with **Random themes** on, from 8 random ones), and everyone answers one question from it. An answer can't be changed.
   With **Time limit** on, the clock starts at 4 seconds per player and each answer takes 2 seconds
   off, but can't push it below 3. Without it there's no limit.
6. When everyone has answered, or time runs out, the answer and explanation show. Any player can tap **Next** to move
   everyone on.
7. After the last round, the highest score wins. Ties share the win.

The scores are always on screen. On the host page each player has a **Kick** button, for when
someone has stopped answering. **Leave game** removes that player straight away. If only one player
remains, the game ends.

**Play again (keep players)** returns everyone to the lobby.

### Testing on one computer

Each player needs a separate browser session:

- Host: a normal browser window at `/party/host`.
- Player 1: a private window at `http://localhost:8080/j/CODE`.
- Player 2: a different browser at the same address.

Replace `CODE` with the room code from the host page. Two private windows in the same browser
usually share a session, so they count as one player.

### Scoring

For the picker:

- If right, plus the number of players in the game, counting the picker.
- -1 for each other player who is right, even if the picker is wrong.

For everyone else: +1 if right, whether or not the picker was.

For example, with 4 players, if the picker and one other are right, the picker gets 4 - 1 = 3 and
the other gets 1. Someone who has been kicked or has left doesn't count towards the number of players.

## 4. Play online with Cloudflare

To play with people who aren't on your Wi-Fi, a free Cloudflare Tunnel gives the app a public
`https://` address. It works without a Cloudflare account and without opening any ports on your
router.

### Install cloudflared (once)

```powershell
winget install --id Cloudflare.cloudflared
```

Or download the Windows `.msi` from
<https://github.com/cloudflare/cloudflared/releases/latest>. Open a new PowerShell window afterwards
so the `cloudflared` command is found.

### Host a game online

You need two PowerShell windows.

1. **Window 1: start the tunnel.**

   ```powershell
   cloudflared tunnel --url http://localhost:8080
   ```

   After a few seconds it prints a box like this. Copy the address:

   ```
   |  Your quick Tunnel has been created! Visit it at:  |
   |  https://some-random-words.trycloudflare.com       |
   ```

2. **Window 2: start the app with that address.** From the project folder:

   ```powershell
   $env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA Ultimate\jbr"
   .\gradlew.bat bootRun --args="--trivia.public-url=https://some-random-words.trycloudflare.com"
   ```

   Use your own address from step 1, starting with `https://` and with no `/` at the end.

3. On the computer, open <http://localhost:8080/party/host> (or <http://localhost:8080/host>). The
   first join address listed is the online one. Send it to your friends. They open it in any
   browser and enter a name, as in section 3.

4. When you're done, press Ctrl+C in both windows. The address stops working as soon as the tunnel
   stops.

Each time you start `cloudflared` this way you get a new random address, so repeat steps 1 and 2
with the new one. People on your Wi-Fi can still use the local addresses at the same time.

### What people online can and can't do

To keep your computer safe, anyone coming in through the tunnel can only join a game, play, chat
and leave. Everything else answers "This page isn't available online", including:

- the host pages and their buttons: starting, kicking, closing, and removing or resetting themes
- the home page, single player, the pass-the-device game and the question list

So host from the computer running the app, at `localhost`, or set a host password (section 5,
step 2: start the app with `--trivia.host-password=...`) and sign in at `/host/login`. Some other tips:

- Only share the join link with people you want in the game.
- Don't leave the tunnel running when you're not playing.
- Online players with a slow connection may be a little behind, which matters for the
  first-correct point.

### If online play doesn't work

| Problem | Fix |
|---|---|
| `cloudflared` isn't recognised | Open a new PowerShell window after installing, or reinstall it |
| The host page doesn't show the online address | Start the app with `--trivia.public-url=...` as in step 2, then reload the host page |
| Friends get an error page from Cloudflare | Check the app is running and says `Started TriviaQuizApplication`, and that the tunnel points at the right port (8080, or 8081 if you changed it) |
| Friends see "This page isn't available online" | They opened something other than the join link. Send them the full `.../j/CODE` address |
| The address stopped working | The tunnel was closed or restarted. Start it again and use the new address |

## 5. Host on Render (free, always online)

Render runs the app for you at a fixed `https://...onrender.com` address, so nobody needs your
computer. Everything here is free and needs no card. It takes about 30 minutes the first time.

How it fits together:

- **Render** runs the app. Its free disk is wiped on every restart, so themes can't live there.
- **Neon** is a free database that keeps the themes, used questions and flags.
- **Google AI Studio** (Gemini), **Tavily** and **Groq** are only needed to make themes with AI
  (section 6). You can skip them and add them later.

Copy each key or link into a note as you go: you paste them all into Render in step 6.

### 1. Neon: the database

1. Go to <https://neon.com> and click **Sign up**. Signing in with GitHub or Google is fine.
2. Create a project. Name it `trivia`, leave the Postgres version as it is, and pick the region
   nearest you (and later choose the same area on Render, e.g. Frankfurt or Ohio).
3. On the project dashboard, click **Connect**. Copy the connection string. It looks like
   `postgresql://neondb_owner:...@ep-something.eu-central-1.aws.neon.tech/neondb?sslmode=require`.
   This is your **`DATABASE_URL`**. Treat it like a password.

The app creates its table the first time it starts. Nothing else to set up.

### 2. A host password

Make one up. This is your **`TRIVIA_HOST_PASSWORD`**. On Render, every visitor is "online", so
without it nobody, not even you, can open the host pages. Players never need it.

### 3. Google AI Studio: Gemini (writes the questions)

1. Go to <https://aistudio.google.com> and sign in with a Google account.
2. Click **Get API key**, then **Create API key**. Let it create a new project if it asks.
3. Copy the key. This is your **`GEMINI_API_KEY`**.

Don't add billing: the free tier is enough, and without billing you can't be charged.

### 4. Tavily: web search

1. Go to <https://tavily.com> and sign up (free plan: 1,000 searches a month, no card).
2. Your API key is on the dashboard, starting `tvly-`. This is your **`TAVILY_API_KEY`**.

### 5. Groq: the fact-checker

1. Go to <https://console.groq.com> and sign up (free, no card).
2. Open **API Keys** and click **Create API Key**. Name it `trivia` and copy it. This is your
   **`GROQ_API_KEY`**.

Optional: without it, a second Gemini call does the fact-check instead, but a different AI checking
the writer's work catches more mistakes.

### 6. Render: the web service

1. Go to <https://dashboard.render.com> and sign in.
2. Click **New +**, then **Web Service**.
3. Choose **Public Git Repository**, paste `https://github.com/micmac303/TriviaQuiz` and click
   **Connect**.
4. Fill in:
   - **Name**: `trivia-quiz` (it becomes part of the address).
   - **Region**: nearest you, ideally the same area as the Neon database.
   - **Branch**: `main`.
   - **Language** (or **Runtime**): **Docker**. Render finds the `Dockerfile` itself.
   - **Instance Type**: **Free**.
5. Under **Environment Variables**, add each one (**Add Environment Variable**, name then value):

   | Name | Value |
   |---|---|
   | `DATABASE_URL` | the Neon connection string |
   | `TRIVIA_HOST_PASSWORD` | your host password |
   | `GEMINI_API_KEY` | from AI Studio (optional) |
   | `TAVILY_API_KEY` | from Tavily (optional) |
   | `GROQ_API_KEY` | from Groq (optional) |

6. Open **Advanced** and set **Health Check Path** to `/css/styles.css`.
7. Click **Create Web Service** (or **Deploy Web Service**). The first build takes 5 to 10 minutes.
   It's ready when the log says `Started TriviaQuizApplication` and the page shows **Live**.

The address is at the top of the service page, like `https://trivia-quiz-abcd.onrender.com`. The
app finds it itself, so the join links and QR codes on the host page use it.

The repo also has a `render.yaml` describing the same service. It's optional: Render's Blueprints
need the repo connected through a GitHub account, so with a public repo URL ignore it and use the
steps above.

### 7. A Deploy Hook, to update the app

A public repo isn't connected to your Render account, so Render doesn't redeploy when `main`
changes. A Deploy Hook is a secret link that does it:

1. On the service, open **Settings** and find **Deploy Hook**. Copy the URL.
2. Keep it secret: anyone with it can redeploy your app.
3. After changes are merged into `main`, run it:

   ```bash
   curl -X POST "https://api.render.com/deploy/srv-...?key=..."
   ```

   Or click **Manual Deploy**, then **Deploy latest commit**, on the service page.

Redeploying ends any game in progress (rooms live in memory). Themes are safe in Neon.

### 8. First game

1. Open `https://<your-app>.onrender.com/host/login` and enter the host password. You land on the
   Theme Party host page.
2. Bring your themes over: on the computer that has them, run the app as usual, open
   <http://localhost:8080/party/host> and click **Download all themes (.zip)**. Then on the Render
   host page, choose that file under **Upload** and click **Upload**.
3. Send players the join link or let them scan the QR code. They don't need a password.

The host page says where themes are kept: "the database". If it warns they'll be lost on restart,
`DATABASE_URL` isn't set: check step 6.

### Free-tier things to know

- After 15 minutes with no visitors the app sleeps. The next visit takes about a minute to wake it,
  so open the host page a minute before people join. During a game the phones keep it awake.
- A restart or redeploy ends games in progress, but never loses themes.
- Neon's free database is plenty for themes (1 GB).

### Use the same themes on your computer

Set `DATABASE_URL` before starting the app and it uses the Neon themes instead of `themes/`:

```bash
DATABASE_URL='postgresql://...' ./gradlew bootRun
```

```powershell
$env:DATABASE_URL = 'postgresql://...'
.\gradlew.bat bootRun
```

Changes show on Render within 10 seconds, or at once with **Refresh themes**.

To review or edit the hosted themes as files (for example with Claude Code), copy them into a
folder, edit them, and copy them back. Neither command deletes anything:

```bash
DATABASE_URL='postgresql://...' ./gradlew bootRun --args='--trivia.sync=pull --trivia.sync-dir=/path/to/folder'
DATABASE_URL='postgresql://...' ./gradlew bootRun --args='--trivia.sync=push --trivia.sync-dir=/path/to/folder'
```

Pull writes every theme into the folder, replacing files of the same name. Push saves every valid
`.json` in the folder, replacing themes of the same name, and lists any it left out.

### If hosting doesn't work

| Problem | Fix |
|---|---|
| The build fails | Open the deploy's log on Render. Check **Branch** is `main` and the language is Docker |
| "This page isn't available online" on the host page | Sign in first at `/host/login` |
| `/host/login` says not found | `TRIVIA_HOST_PASSWORD` isn't set. Add it under **Environment**, which redeploys |
| The app won't start, and the log mentions the database | Check `DATABASE_URL` is Neon's whole connection string, starting `postgresql://` |
| Themes vanished after a restart | `DATABASE_URL` wasn't set, so they were on Render's temporary disk. Set it and upload again |
| The page takes ages to open | It was asleep. Wait a minute |

## 6. Make themes with AI

On the host page, under **Make a theme**, type a theme (and optionally paste links to good pages,
such as a fan wiki) and click **Make theme**. It takes a minute or two. You only see how many
questions it kept, never the questions, so you can still play.

How it works:

1. Gemini plans about 6 web searches from different angles (people, plot, behind the scenes,
   quotes, records) and pins down which meaning you want ("Outer Banks, the Netflix series").
2. Tavily runs them and returns the pages' text. Your links and Wikipedia's article are added.
3. Gemini writes about 14 easy, 14 medium and 14 hard questions using only those pages.
4. A separate AI (Groq, or a second Gemini call) fact-checks them **blind**: it sees the pages,
   the question and the four answers shuffled, but not which one is meant to be right, and answers
   itself. A question is kept only if it gives the same answer, is sure, and finds exactly one
   right answer.
5. Up to 10 of each difficulty are saved as a new theme.

It needs `GEMINI_API_KEY` and `TAVILY_API_KEY` (and ideally `GROQ_API_KEY`) set where the app
runs: on Render as in section 5, or on your computer before `bootRun`. Each theme uses about 3
Gemini requests and 6 Tavily searches, well inside the free limits.

The free AI models are good at facts from the pages but not as good at writing as the best paid
ones. For themes that matter, review them afterwards, or ask Claude Code (see "Use the same themes
on your computer" above).

If it fails, the message says why: usually the AI was busy (wait a minute), or too few questions
passed the fact-check (try again, or paste a link with more detail). To use a different model, set
`trivia.gemini.model` or `trivia.checker.model` (e.g. `TRIVIA_GEMINI_MODEL` on Render).

## Other modes

- Single player: choose a category on the home page and click **Start quiz**.
- Networked game: `/host`
- Pass-the-device game: `/multiplayer`

These get their questions from Open Trivia DB, so they need internet.

## Run the tests

```powershell
$env:JAVA_HOME = "$env:LOCALAPPDATA\Programs\IntelliJ IDEA Ultimate\jbr"
.\gradlew.bat test
```

One test calls Open Trivia DB, so it fails without internet.

## If it doesn't work

| Problem | Fix |
|---|---|
| Gradle complains about the Java or JVM version | Set `JAVA_HOME` as in step 1, in the same window |
| Port 8080 is in use | Run `$env:SERVER_PORT = 8081` before starting, and use 8081 in the addresses |
| Phones can't open the address | Allow Java through Windows Firewall, use the same Wi-Fi and avoid guest networks |
| The host page lists several addresses | Try each one. VPNs and virtual adapters add extras |
| A theme doesn't appear | Check that it ends in `.json` (not `.json.txt`) and is in `themes/`, then refresh |
| The game disappeared | Rooms are in memory, so a restart clears them. Idle rooms are removed after 2 hours |
| The game stops when the computer sleeps | Keep the computer awake while hosting |
