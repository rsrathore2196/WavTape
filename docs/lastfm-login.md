# Last.fm account login

Listeners sign in from **Accounts & Connections** with their Last.fm username and password. WavTape exchanges them over HTTPS for a mobile session, stores the session in encrypted device storage, and discards the password. [Last.fm mobile-session API](https://www.last.fm/api/show/auth.getMobileSession)

Builds need their own `LASTFM_API_KEY` and `LASTFM_SECRET`. Supply them in the untracked root `.env` file, as Gradle properties, or as environment variables. A build with neither valid build credentials nor a saved configuration displays a setup message. [Register a Last.fm API account](https://www.last.fm/api/account/create)
