package app.parley

import android.app.Application
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import app.parley.background.AppWorkerFactory
import app.parley.background.Attention
import app.parley.background.ScanWorker
import app.parley.background.SignInReminder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ParleyApp : Application(), HasAppGraph, Configuration.Provider {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    override val graph: RealAppGraph by lazy { RealAppGraph(this, scope) }

    override val workManagerConfiguration: Configuration by lazy {
        val factories = DelegatingWorkerFactory().apply {
            addFactory(AppWorkerFactory(graph.newCalls, graph.export))
            graph.workerFactories.forEach(::addFactory)
        }
        Configuration.Builder().setWorkerFactory(factories).build()
    }

    override fun onCreate() {
        super.onCreate()
        graph.start()
        ScanWorker.schedule(this)
        scope.launch { graph.updates.reschedule() }
        scope.launch { SignInReminder(Attention(this@ParleyApp)).watch(graph.backup, graph.settings) }
        scope.launch { graph.export.watch() }
        scope.launch { graph.backup.watchTranscripts() }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                graph.newCalls.start()
                scope.launch { graph.export.check() }
            }
        })
    }
}
