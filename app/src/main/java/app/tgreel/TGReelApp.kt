package app.tgreel

import android.app.Application
import app.tgreel.data.db.AppDatabase
import app.tgreel.data.prefs.AppPrefs
import app.tgreel.data.repo.FeedRepository
import app.tgreel.data.td.TdRepository
import app.tgreel.playback.PlayerPool
import app.tgreel.playback.PreloadScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

class TGReelApp : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var prefs: AppPrefs
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var tdRepository: TdRepository
        private set
    lateinit var feedRepository: FeedRepository
        private set
    lateinit var playerPool: PlayerPool
        private set
    lateinit var preloadScheduler: PreloadScheduler
        private set

    override fun onCreate() {
        super.onCreate()
        prefs = AppPrefs(this)
        database = AppDatabase.get(this)
        tdRepository = TdRepository(this)
        feedRepository = FeedRepository(tdRepository, database.feedDao())
        playerPool = PlayerPool(this, tdRepository, maxPlayers = 2)
        preloadScheduler = PreloadScheduler(this, tdRepository, appScope)
    }
}
