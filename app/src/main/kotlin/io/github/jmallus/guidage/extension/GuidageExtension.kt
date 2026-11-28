package io.github.jmallus.guidage.extension

import android.util.Log
import io.github.jmallus.guidage.core.AlertEngine
import io.github.jmallus.guidage.karoo.GuidanceProvider
import io.github.jmallus.guidage.karoo.RideDataProvider
import io.github.jmallus.guidage.karoo.consumerFlow
import io.github.jmallus.guidage.settings.SettingsRepository
import io.hammerhead.karooext.KarooSystemService
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.extension.KarooExtension
import io.hammerhead.karooext.models.ActiveRidePage
import io.hammerhead.karooext.models.RideProfile
import io.hammerhead.karooext.models.RideState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Extension « Guidage » : champs de données et alertes construits à partir de
 * l'itinéraire chargé dans le Karoo. Tout est calculé localement, sans réseau.
 */
class GuidageExtension : KarooExtension(EXTENSION_ID, VERSION) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private lateinit var karooSystem: KarooSystemService
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var provider: GuidanceProvider
    private lateinit var rideDataProvider: RideDataProvider
    private lateinit var alertPresenter: AlertPresenter

    override val types: List<DataTypeImpl> by lazy {
        // Le Tableau de bord, sa variante Gravel et le Tableau de guidage sont mis de côté avec
        // le fond de carte hors ligne, qu'ils dessinent ou dont ils tirent leurs carrefours :
        // leur code reste, prêt à revenir, mais ils ne sont plus proposés. Pour les rendre,
        // les réinscrire ici et dans res/xml/extension_info.xml, rétablir le RoadMapRepository
        // et son déballage dans onCreate, et l'étape « Embarquer le fond de carte » du CI.
        listOf(
            EdgeDataType(provider, rideDataProvider, settingsRepository, extension),
            CompactDataType(provider, rideDataProvider, settingsRepository, extension),
            ProfileDataType(provider, settingsRepository, extension),
            MonteeDataType(provider, rideDataProvider, settingsRepository, extension),
            MonteeDataType(provider, rideDataProvider, settingsRepository, extension, MoitieProfil.HAUT, pageActive),
            MonteeDataType(provider, rideDataProvider, settingsRepository, extension, MoitieProfil.BAS, pageActive),
        ) + Bilan.entries.map { LevelDataType(it, provider, rideDataProvider, extension) }
    }

    /**
     * La page affichée en sortie, dont les deux moitiés du profil scindé lisent la hauteur de
     * l'autre. Écoutée seulement tant qu'un champ la demande.
     */
    private val pageActive: StateFlow<RideProfile.Page?> by lazy {
        karooSystem.consumerFlow<ActiveRidePage>()
            .map<ActiveRidePage, RideProfile.Page?> { it.page }
            .stateIn(scope, SharingStarted.WhileSubscribed(), null)
    }

    override fun onCreate() {
        super.onCreate()
        karooSystem = KarooSystemService(this)
        settingsRepository = SettingsRepository(this)
        provider = GuidanceProvider(karooSystem, scope)
        rideDataProvider = RideDataProvider(
            karooSystem,
            scope,
            settingsRepository.settings.map { it.wPrime }.distinctUntilChanged(),
        )
        alertPresenter = AlertPresenter(this)

        karooSystem.connect { connected ->
            Log.i(TAG, "Karoo system connected: $connected")
        }

        scope.launch { runAlerts() }
    }

    override fun onDestroy() {
        scope.cancel()
        karooSystem.disconnect()
        super.onDestroy()
    }

    /**
     * Surveille la progression sur l'itinéraire et déclenche les annonces.
     * Les alertes ne sont émises que pendant l'enregistrement d'une sortie.
     */
    private suspend fun runAlerts() {
        val engine = AlertEngine(resupplyTypes = ResupplyTypes.ALL)
        val rideState = karooSystem.consumerFlow<RideState>().onStart { emit(RideState.Idle) }

        combine(
            provider.snapshot,
            settingsRepository.settings,
            rideState,
        ) { snapshot, settings, ride ->
            Triple(snapshot, settings, ride)
        }.collect { (snapshot, settings, ride) ->
            engine.updateSettings(settings.alerts)
            // L'annonce compte les mêmes points que le champ : sans quoi la voix nommerait un
            // dernier ravitaillement que l'écran, réglé sur l'eau seule, ne montre pas.
            engine.resupplyTypes = ResupplyTypes.of(settings.resupplyWaterOnly)
            if (ride !is RideState.Recording) return@collect

            engine.evaluate(snapshot.state).forEach { alert ->
                alertPresenter.toInRideAlert(alert, snapshot.units)?.let { inRideAlert ->
                    Log.d(TAG, "Dispatching alert ${alert.key}")
                    karooSystem.dispatch(inRideAlert)
                }
            }
        }
    }

    companion object {
        /** Doit correspondre à l'attribut `id` de res/xml/extension_info.xml. */
        const val EXTENSION_ID = "guidage"
        private const val VERSION = "1.0"
        private const val TAG = "GuidageExtension"
    }
}
