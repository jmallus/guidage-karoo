package io.github.jmallus.guidage.extension

import android.content.Context
import androidx.compose.ui.unit.DpSize
import androidx.glance.appwidget.ExperimentalGlanceRemoteViewsApi
import androidx.glance.appwidget.GlanceRemoteViews
import androidx.glance.layout.ContentScale
import io.github.jmallus.guidage.karoo.GuidanceProvider
import io.github.jmallus.guidage.karoo.RideData
import io.github.jmallus.guidage.karoo.RideDataProvider
import io.github.jmallus.guidage.settings.SettingsRepository
import io.github.jmallus.guidage.ui.BitmapField
import io.github.jmallus.guidage.ui.FieldPalette
import io.github.jmallus.guidage.ui.ProfileRenderer
import android.graphics.Bitmap
import io.hammerhead.karooext.extension.DataTypeImpl
import io.hammerhead.karooext.models.RideProfile
import io.hammerhead.karooext.internal.ViewEmitter
import io.hammerhead.karooext.models.UpdateGraphicConfig
import io.hammerhead.karooext.models.ViewConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Champ graphique « Profil de montée » : le bandeau du bas du tableau de bord, seul.
 *
 * Il ne répond pas à la question du « Profil à venir » — ce qui reste de la journée, à
 * l'échelle comprimée — mais à celle du bandeau : ce qui arrive, sur la portée réglée, et
 * dans une côte la côte entière du pied au sommet, recalée sur le ClimbPro du Karoo. Le
 * construire par le même chemin que le bandeau garantit qu'il en dit exactement autant.
 *
 * Avec une [moitie], c'est l'une des deux parts du profil scindé (voir [ProfilScinde]) : le
 * même profil, dessiné à la hauteur des deux champs réunis, dont celui-ci ne garde que sa part.
 */
@OptIn(ExperimentalGlanceRemoteViewsApi::class)
class MonteeDataType(
    private val provider: GuidanceProvider,
    private val rideDataProvider: RideDataProvider,
    private val settingsRepository: SettingsRepository,
    extension: String,
    private val moitie: MoitieProfil? = null,
    /** La page en cours, pour lire la hauteur de l'autre moitié ; inutile au champ entier. */
    private val pageActive: Flow<RideProfile.Page?> = flowOf(null),
) : DataTypeImpl(extension, moitie?.typeId ?: TYPE_ID) {

    private val glance = GlanceRemoteViews()

    override fun startView(context: Context, config: ViewConfig, emitter: ViewEmitter) {
        val job = CoroutineScope(Dispatchers.IO).launch {
            FieldReportStore(context).record(typeId, config)
            emitter.onNext(UpdateGraphicConfig(showHeader = false))

            combine(
                provider.snapshot,
                if (config.preview) flowOf(RideData()) else rideDataProvider.data,
                settingsRepository.settings,
            ) { snapshot, rideData, settings -> Triple(snapshot, rideData, settings) }
                // Les relevés se lisent au rythme de PERIODE_RENDU_MS, avant de bâtir le
                // modèle, et un rendu en cours n'empile pas ceux qui arrivent.
                .auPlusUneFoisPar(PERIODE_RENDU_MS)
                .map { (snapshot, rideData, settings) ->
                    DashboardModels.profilMontee(
                        context, snapshot, settings,
                        preview = config.preview && !snapshot.state.navigating,
                        rideData = rideData,
                        nowMillis = System.currentTimeMillis(),
                        avecMesures = true,
                    )
                }
                .distinctUntilChanged()
                .combine(rangsAutre()) { model, rangsAutre -> model to rangsAutre }
                .map { (model, rangsAutre) ->
                    val (width, height) = FieldSize.of(config)
                    val palette = FieldPalette.of(context)
                    if (moitie == null) {
                        ProfileRenderer.render(width, height, model, palette)
                    } else {
                        val cadre = ProfilScinde.cadre(moitie, height, config.gridSize.second, rangsAutre)
                        val entier = ProfileRenderer.render(width, cadre.hauteurTotale, model, palette)
                        Bitmap.createBitmap(entier, 0, cadre.decalage, width, height)
                    }
                }
                .collect { bitmap ->
                    // FillBounds et non Fit : la place réelle diffère de celle annoncée, et Fit
                    // laissait des bandes vides de part et d'autre — relevé sur le Karoo avec le
                    // profil scindé, dont les deux moitiés perdaient ainsi toute la largeur.
                    val composed = glance.compose(context, DpSize.Unspecified) { BitmapField(bitmap, ContentScale.FillBounds) }
                    emitter.updateView(composed.remoteViews)
                }
        }
        emitter.setCancellable { job.cancel() }
    }

    /** La hauteur de l'autre moitié sur la grille ; null pour le champ entier ou si elle manque. */
    private fun rangsAutre(): Flow<Int?> =
        if (moitie == null) {
            flowOf(null)
        } else {
            pageActive.map { ProfilScinde.rangsAutre(it, moitie, extension) }.distinctUntilChanged()
        }

    companion object {
        const val TYPE_ID = "montee"
    }
}
