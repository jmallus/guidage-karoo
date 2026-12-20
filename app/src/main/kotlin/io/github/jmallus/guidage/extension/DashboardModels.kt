package io.github.jmallus.guidage.extension

import android.content.Context
import io.github.jmallus.guidage.R
import io.github.jmallus.guidage.core.Format
import io.github.jmallus.guidage.core.Geo
import io.github.jmallus.guidage.core.GeoPoint
import io.github.jmallus.guidage.core.Guidance
import io.github.jmallus.guidage.core.GuidanceState
import io.github.jmallus.guidage.core.GuidanceZoneType
import io.github.jmallus.guidage.core.PorteeCarte
import io.github.jmallus.guidage.core.ProfileWindow
import io.github.jmallus.guidage.core.Route
import io.github.jmallus.guidage.core.SurfaceClass
import io.github.jmallus.guidage.core.Surfaces
import io.github.jmallus.guidage.core.Units
import io.github.jmallus.guidage.core.Zones
import io.github.jmallus.guidage.core.map.RoadSegment
import io.github.jmallus.guidage.karoo.GuidanceSnapshot
import io.github.jmallus.guidage.karoo.RideData
import io.github.jmallus.guidage.settings.GuidageSettings
import io.github.jmallus.guidage.ui.DashboardModel
import io.github.jmallus.guidage.ui.DrivetrainModel
import io.github.jmallus.guidage.ui.FieldPalette
import io.github.jmallus.guidage.ui.GraphPoi
import io.github.jmallus.guidage.ui.GuidanceZone
import io.github.jmallus.guidage.ui.MapModel
import io.github.jmallus.guidage.ui.MapPoi
import io.github.jmallus.guidage.ui.Mesure
import io.github.jmallus.guidage.ui.ProfileFieldModel
import io.github.jmallus.guidage.ui.PreviewData
import io.github.jmallus.guidage.ui.RouteGraphModel
import io.github.jmallus.guidage.ui.Tile
import kotlin.math.roundToInt

/**
 * Le fond de carte, vu du constructeur de modèle.
 *
 * Le tableau de bord n'a pas à savoir d'où viennent les voies : de la carte hors ligne
 * installée sur l'appareil, du décor de l'aperçu, ou de ce que le simulateur lui donne. Cette
 * interface est ce qui permet au simulateur d'exécuter le vrai code d'affichage sans embarquer
 * quarante méga-octets de Normandie.
 */
interface RoadSource {

    /** Les voies autour de [position], dans un rayon de [radiusMeters]. */
    fun roads(position: GeoPoint?, radiusMeters: Double): List<RoadSegment>

    /**
     * Pourquoi il n'y en a aucune, à porter discrètement sur la carte vide.
     *
     * Null quand l'absence de voie ne demande rien au coureur — l'aperçu et le simulateur
     * ont leur décor, et n'ont donc rien à expliquer.
     */
    fun notice(context: Context, position: GeoPoint?): String?
}

/**
 * Ce que le tableau de bord affiche, construit à partir de l'état de la sortie.
 *
 * Extrait du champ lui-même pour qu'une seule et même construction serve à l'extension et au
 * simulateur de bureau : ce que montre le simulateur est alors ce que montrera l'appareil, au
 * lieu d'en être une deuxième écriture qui dérive.
 */
object DashboardModels {

    fun build(
        context: Context,
        snapshot: GuidanceSnapshot,
        rideData: RideData,
        settings: GuidageSettings,
        preview: Boolean,
        roadSource: RoadSource,
        nowMillis: Long = System.currentTimeMillis(),
        /** La version gravel : carte toujours, colonne vitesse · puissance · cœur, rapport. */
        gravel: Boolean = false,
    ): DashboardModel {
        val state = if (preview) {
            GuidanceState(PreviewData.route, PreviewData.DISTANCE_ALONG_ROUTE, null, null)
        } else {
            snapshot.state
        }

        val units = snapshot.units
        return DashboardModel(
            guidance = when (if (gravel) GuidanceZoneType.MAP else settings.guidanceZone) {
                GuidanceZoneType.MAP -> GuidanceZone.Map(
                    mapModel(
                        context, snapshot, state, preview, rideData,
                        PorteeCarte.of(settings.mapZoom),
                        roadSource, nowMillis,
                    ),
                )
                GuidanceZoneType.PROFILE -> GuidanceZone.Profile(profileModel(context, state, settings))
            },
            topTiles = effortTiles(context, units, rideData),
            drivetrain = drivetrainModel(context, rideData),
            heartRateTile = heartRateTile(context, rideData),
            remainingTile = remainingTile(context, rideData, units),
            profileBand = if (gravel) {
                profilMontee(context, snapshot, settings, preview, rideData, nowMillis)
            } else {
                profileBand(context, snapshot, settings, preview, rideData, nowMillis)
            },
            palette = FieldPalette.of(context),
            colonneGravel = if (gravel) {
                effortTiles(context, units, rideData).let { listOf(it[0], it[2]) } + heartRateTile(context, rideData)
            } else {
                emptyList()
            },
        )
    }

    /**
     * Bandeau du bas : le champ « Profil à venir », tel quel.
     *
     * Il ne dépend pas de la présence d'une côte. Un bandeau qui apparaît au pied d'une bosse
     * et disparaît au sommet oblige à réapprendre la mise en page de l'écran chaque fois qu'il
     * surgit, et se dérobe précisément quand on voudrait savoir si le faux plat qu'on subit
     * en est un.
     *
     * Il a montré tout le parcours restant, sur l'échelle comprimée au loin. Une sortie
     * réelle a montré la limite de ce cadrage : sur une journée entière, la compression écrase
     * les côtes contre le fond de la fenêtre et l'on ne se rend plus compte de ce qui arrive.
     * C'est logique — la compression est faite pour répondre à « qu'est-ce qui reste », et le
     * bandeau est regardé pour savoir « qu'est-ce qui arrive ».
     *
     * Il porte donc la portée réglée, à échelle régulière — sauf dans une côte, où il se cadre
     * sur elle du pied au sommet, en couleurs de pente, et revient à la portée au sommet. La
     * mise en page ne bouge pas : c'est le contenu du bandeau qui change, pas sa place. Le champ « Profil à venir », lui,
     * garde tout le restant comprimé : les deux ne divergent pas par négligence, ils
     * répondent chacun à sa question, et c'est le même modèle et le même rendu qui servent
     * les deux.
     */
    /**
     * Le bandeau, avec le rapport engagé dans son coin haut droit : celui du tableau gravel,
     * du champ « Profil de montée » et de Ride + Climb dans une côte. Une seule construction,
     * pour qu'ils écrivent le rapport de la même façon.
     */
    internal fun profilMontee(
        context: Context,
        snapshot: GuidanceSnapshot,
        settings: GuidageSettings,
        preview: Boolean,
        rideData: RideData,
        nowMillis: Long,
        /**
         * Vrai pour le champ « Profil de montée », qui écrit aussi puissance et cœur — hors
         * côte seulement : dans la vue de côte, le coureur ne veut que le rapport.
         */
        avecMesures: Boolean = false,
    ): ProfileFieldModel {
        val bande = profileBand(context, snapshot, settings, preview, rideData, nowMillis)
        return bande.copy(
            rapport = GuidageModels.rapport(drivetrainModel(context, rideData)),
            mesures = if (avecMesures && bande.climbZoom == null) mesuresMontee(rideData) else emptyList(),
        )
    }

    /**
     * Puissance sur 3 s et fréquence cardiaque, sur la couleur de leur zone.
     *
     * Toujours les deux, « -- » à défaut de capteur : une valeur absente ne doit pas faire
     * glisser l'autre à sa place, où sa couleur la ferait prendre pour elle.
     */
    internal fun mesuresMontee(rideData: RideData): List<Mesure> = listOf(
        Mesure(
            rideData.power?.toInt()?.toString() ?: PLACEHOLDER,
            rideData.power?.let { Zones.powerColor(it, rideData.powerZones) },
        ),
        Mesure(
            rideData.heartRate?.toInt()?.toString() ?: PLACEHOLDER,
            rideData.heartRate?.let { Zones.heartRateColor(it, rideData.heartRateZones) },
        ),
    )

    internal fun profileBand(
        context: Context,
        snapshot: GuidanceSnapshot,
        settings: GuidageSettings,
        preview: Boolean,
        rideData: RideData,
        nowMillis: Long,
    ): ProfileFieldModel =
        // Jamais nul : sans profil, le bandeau garde sa place et porte son message, au lieu
        // de rendre sa hauteur au reste de l'écran le temps d'un reroutage.
        FieldModels.profile(
            context, snapshot, settings, preview,
            zoom = settings.graphZoom,
            compteur = rideData.distance,
            nowMillis = nowMillis,
            coteKaroo = rideData.climb,
        )

    internal fun mapModel(
        context: Context,
        snapshot: GuidanceSnapshot,
        state: GuidanceState,
        preview: Boolean,
        rideData: RideData,
        portee: PorteeCarte,
        roadSource: RoadSource,
        nowMillis: Long,
    ): MapModel {
        val route = state.route
        val location = if (preview) PreviewData.location else snapshot.location
        // Le point rapporté par le Karoo a déjà quelques secondes ; on l'avance le long du
        // tracé à la vitesse courante, sans quoi le coureur se voit derrière lui-même à
        // l'approche du carrefour, là précisément où il regarde la carte.
        val suivie = location?.suivie(route, state.distanceAlongRoute, nowMillis, rideData.speed)
        val position = suivie?.point
        // On lit un peu au-delà du cadre : en cap en haut, la fenêtre tourne avec le coureur
        // et ses coins balaient plus loin que la portée annoncée.
        val roads = if (preview) {
            PreviewData.roads
        } else {
            roadSource.roads(position, portee.rangeMeters * ROADS_RADIUS_FACTOR)
        }
        return MapModel(
            roads = roads,
            roadsMessage = if (roads.isEmpty() && !preview) roadSource.notice(context, position) else null,
            path = route?.path.orEmpty(),
            distanceAlongRoute = state.distanceAlongRoute,
            rejoinPath = route?.rejoinPath.orEmpty(),
            trailPaths = trailPaths(route, surTrace(route, position, state.distanceAlongRoute), roads, portee.rangeMeters),
            position = position,
            heading = suivie?.heading,
            pois = route?.pois.orEmpty().mapNotNull { poi ->
                poi.position?.let { MapPoi(it, PoiLabels.label(context, poi)) }
            },
            rangeMeters = portee.rangeMeters,
            chevronRangeMeters = portee.chevronMeters,
            offRoute = rideData.onRoute == false,
            emptyMessage = context.getString(
                if (route == null) R.string.field_no_route else R.string.field_waiting_for_position,
            ),
        )
    }

    /**
     * Les portions de l'itinéraire visibles qui passent sur un chemin.
     *
     * Le calcul est le même que celui du champ « Revêtement » — échantillonner le tracé,
     * chercher pour chaque échantillon la voie du fond qui passe dessous — mais sur la
     * fenêtre de la carte au lieu des cinq kilomètres de ce champ, et sans son cache : il
     * porte ici sur quelques dizaines d'échantillons contre plus de cent, et les voies sont
     * déjà en main puisque la carte vient de les demander pour les dessiner.
     *
     * Le seuil d'absorption descend aussi. Cent cinquante mètres conviennent à un champ qui
     * regarde loin — en deçà, ce n'est pas un revêtement mais un carrefour attrapé au
     * passage. Sur une carte à trois cents mètres de portée, ce seuil effacerait la moitié
     * de ce qu'on regarde.
     */
    /**
     * Où se tient le coureur sur le tracé géométrique, en mètres depuis son départ.
     *
     * La distance le long de l'itinéraire que publie le Karoo n'est pas celle du tracé décodé :
     * sa longueur diffère un peu de celle annoncée, et l'écart grandit au fil de la sortie. La
     * reporter telle quelle sur le tracé posait les rayures de chemin des centaines de mètres
     * devant le coureur, et hors de la zone de fond de carte chargée autour de lui : elles
     * apparaissaient et disparaissaient. On l'accroche donc sur le tracé, comme la carte le fait
     * pour sa marque ; la distance du Karoo ne sert qu'à départager deux passages sur une boucle.
     */
    private fun surTrace(route: Route?, position: GeoPoint?, along: Double?): Double? {
        if (route == null || position == null || route.path.size < 2) return along
        return Geo.anchorOnPath(route.path, position, along, TRAIL_ANCHOR_TOLERANCE_METERS)?.distanceAlongPath ?: along
    }

    private fun trailPaths(
        route: Route?,
        along: Double?,
        roads: List<RoadSegment>,
        rangeMeters: Double,
    ): List<List<GeoPoint>> {
        if (route == null || along == null || roads.isEmpty() || route.path.size < 2) return emptyList()
        // Un peu en arrière du coureur : il est dans le bas de la vue, mais le cadre tourne
        // avec son cap et découvre derrière lui à chaque virage.
        val debut = (along - rangeMeters * TRAIL_BEHIND_FRACTION).coerceAtLeast(0.0)
        val portee = rangeMeters * (1.0 + TRAIL_BEHIND_FRACTION)
        return Surfaces.ahead(
            path = route.path,
            segments = roads,
            distanceAlongRoute = debut,
            lookahead = portee,
            minRunMeters = TRAIL_MIN_RUN_METERS,
        )
            .filter { it.surface == SurfaceClass.TRAIL }
            .map { Geo.pathBetween(route.path, it.fromDistance, it.toDistance) }
            .filter { it.size >= 2 }
    }

    private fun profileModel(
        context: Context,
        state: GuidanceState,
        settings: GuidageSettings,
    ): RouteGraphModel {
        val route = state.route
        val along = state.distanceAlongRoute
        if (route == null || along == null) {
            return RouteGraphModel(
                window = ProfileWindow(emptyList(), 0.0, 0.0, 0.0, 0.0),
                position = 0.0,
                emptyMessage = context.getString(R.string.field_no_route),
            )
        }

        val zoom = settings.graphZoom
        val window = Guidance.routeGraphWindow(route, along, zoom.lookaheadMeters)
        return RouteGraphModel(
            window = window,
            position = along,
            climbs = route.climbs,
            pois = route.pois.map { GraphPoi(it.distanceAlongRoute, PoiLabels.label(context, it)) },
            zoomLabel = zoomLabel(settings),
        )
    }

    /**
     * La portée écrite sur le graphe de guidage.
     *
     * Toujours un nombre de kilomètres : le cran « parcours entier » a disparu de l'échelle,
     * qui n'a plus que des portées franches. C'est le champ « Profil à venir » qui montre
     * tout ce qui reste, à l'échelle comprimée faite pour ça.
     */
    private fun zoomLabel(settings: GuidageSettings): String =
        "${(settings.graphZoom.lookaheadMeters / 1_000).toInt()} km"

    /**
     * Bandeau du haut : l'effort instantané, vitesse, cadence, puissance.
     *
     * Vitesse et puissance reçoivent un aplat de fond qui les situe d'un coup d'œil : vert
     * ou rouge selon la moyenne de la sortie pour la première, couleur de zone Karoo pour
     * la seconde. La cadence n'a pas de zones et reste sur fond noir.
     */
    internal fun effortTiles(context: Context, units: Units, rideData: RideData): List<Tile> = listOf(
        Tile(
            label = context.getString(R.string.dashboard_label_speed),
            value = rideData.speed?.let { Format.speed(it, units) } ?: PLACEHOLDER,
            background = rideData.speed?.let { Zones.speedColor(it, rideData.averageSpeed) },
            icon = R.drawable.ic_speed,
        ).splitDecimal(),
        Tile(
            label = context.getString(R.string.dashboard_label_cadence),
            value = rideData.cadence?.toInt()?.toString() ?: PLACEHOLDER,
            icon = R.drawable.ic_cadence,
        ),
        Tile(
            label = context.getString(R.string.dashboard_label_power),
            value = rideData.power?.toInt()?.toString() ?: PLACEHOLDER,
            background = rideData.power?.let { Zones.powerColor(it, rideData.powerZones) },
            icon = R.drawable.ic_power,
        ),
    )

    /**
     * Case de gauche sous la transmission : la fréquence cardiaque, à sa couleur de zone.
     *
     * Elle portait sa zone deux fois — l'aplat de couleur derrière le nombre, et le numéro à
     * sa gauche. Le numéro est parti quand la case a été coupée en deux pour accueillir la
     * distance restante : sur cent seize points de large, il prenait un tiers de la place pour
     * dire ce que la couleur dit déjà. L'aplat reste : il ne coûte pas un point de largeur,
     * la zone se lit sans quitter le nombre des yeux, et c'est ainsi que la vitesse et la
     * puissance l'annoncent en haut de l'écran.
     */
    internal fun heartRateTile(context: Context, rideData: RideData): Tile = Tile(
        label = context.getString(R.string.dashboard_label_heart_rate),
        value = rideData.heartRate?.toInt()?.toString() ?: PLACEHOLDER,
        background = rideData.heartRate?.let { Zones.heartRateColor(it, rideData.heartRateZones) },
        icon = R.drawable.ic_heart_rate,
    )

    /** La transmission, telle que la rapporte le groupe — vide s'il ne rapporte rien. */
    internal fun drivetrainModel(context: Context, rideData: RideData) = DrivetrainModel(
        label = context.getString(R.string.dashboard_label_gears),
        front = rideData.drivetrain.front,
        frontCount = rideData.drivetrain.frontCount,
        frontTeeth = rideData.drivetrain.frontTeeth,
        rear = rideData.drivetrain.rear,
        rearCount = rideData.drivetrain.rearCount,
        rearTeeth = rideData.drivetrain.rearTeeth,
        icon = R.drawable.ic_gears,
    )

    /**
     * La case du restant, à droite du cœur.
     *
     * Elle vient d'un rang de trois — distance parcourue, restant, pente — supprimé après
     * essai sur le vélo : ses voisines redisaient ce que le Karoo enregistre et ce que la
     * silhouette du profil montre, et leur hauteur manquait cruellement aux deux champs du bas,
     * qui écrivaient trop petit pour être lus.
     *
     * Le libellé porte « REST. » et non plus « RESTANT KM ». L'unité y coûtait trois lettres
     * pour redire ce que le réglage du Karoo fixe une fois pour toutes, et le mot entier
     * débordait de la case jusque sous la minicarte. Ce n'est pas que de la propreté : le
     * libellé le plus large du groupe décide de l'icône de **tous** — elle tombe pour tout le
     * monde ou pour personne — et c'est « RESTANT KM » qui privait la fréquence cardiaque de
     * la sienne. En raccourcissant, les deux cases retrouvent leur symbole.
     */
    private fun remainingTile(context: Context, rideData: RideData, units: Units): Tile = Tile(
        label = context.getString(R.string.dashboard_label_remaining),
        value = rideData.distanceRemaining?.let { remainingValue(it, units) } ?: PLACEHOLDER,
        icon = R.drawable.ic_distance_remaining,
    ).splitDecimal()

    /**
     * Détache la décimale, écrite ensuite en exposant et sans séparateur.
     *
     * « 38,5 » devient « 38 » et « 5 » : les chiffres qui portent l'information gardent leur
     * pleine hauteur, et la virgule cesse d'occuper la largeur d'un chiffre pour ne rien
     * dire — la décimale se reconnaît déjà à sa taille et à sa position.
     */
    private fun Tile.splitDecimal(): Tile {
        val separator = value.indexOfLast { it == '.' || it == ',' }
        if (separator < 0 || separator == value.lastIndex) return this
        return copy(value = value.substring(0, separator), decimal = value.substring(separator + 1))
    }

    /**
     * Distance restante sans son unité. Au-delà de 100, la décimale est abandonnée :
     * « 123 » tient dans la case là où « 123,4 » obligerait à rapetisser les chiffres.
     */
    private fun remainingValue(meters: Double, units: Units): String {
        val value = when (units) {
            Units.METRIC -> meters / 1_000
            Units.IMPERIAL -> meters / METERS_PER_MILE
        }
        return if (value >= 100) {
            value.roundToInt().toString()
        } else {
            Format.longDistance(meters, units).substringBefore(' ')
        }
    }

    private const val PLACEHOLDER = "--"
    private const val METERS_PER_MILE = 1609.344

    /** Rayon de lecture du fond de carte, en multiples de la portée affichée. */
    private const val ROADS_RADIUS_FACTOR = 1.6

    /** Part de la portée regardée en arrière du coureur pour les rayures de chemin. */
    private const val TRAIL_BEHIND_FRACTION = 0.5

    /** Écart en deçà duquel deux passages du tracé se départagent par la distance du Karoo (m). */
    private const val TRAIL_ANCHOR_TOLERANCE_METERS = 25.0

    /** Longueur en deçà de laquelle une portion de chemin est absorbée par sa voisine (m). */
    private const val TRAIL_MIN_RUN_METERS = 60.0
}
