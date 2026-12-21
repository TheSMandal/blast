version = 3

cloudstream {
    description = "Movies and series with categories, search, details and episodes."
    authors = listOf("Archive")
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    language = "hi"
    iconUrl = "https://www.google.com/s2/favicons?domain=crunchyroll.com&sz=256"
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
