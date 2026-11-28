package io.github.jmallus.guidage.sim

import io.github.jmallus.guidage.ui.CompactRenderer
import io.github.jmallus.guidage.ui.EdgeModel
import io.github.jmallus.guidage.ui.EdgeRenderer
import io.github.jmallus.guidage.extension.CompactModels
import io.github.jmallus.guidage.extension.EdgeModels
import android.content.Context
import android.graphics.Bitmap
import io.github.jmallus.guidage.core.ClimbProgress
import io.github.jmallus.guidage.core.Geo
import io.github.jmallus.guidage.core.GeoPoint
import io.github.jmallus.guidage.core.Guidance
import io.github.jmallus.guidage.core.GuidanceState
import io.github.jmallus.guidage.core.GuidanceZoneType
import io.github.jmallus.guidage.core.LearnedPace
import io.github.jmallus.guidage.core.MapZoom
import io.github.jmallus.guidage.core.PaceLearner
import io.github.jmallus.guidage.core.Pacing
import io.github.jmallus.guidage.core.RideLevel
import io.github.jmallus.guidage.core.Sun
import io.github.jmallus.guidage.core.Units
import io.github.jmallus.guidage.core.map.RoadSegment
import io.github.jmallus.guidage.extension.Bilan
import io.github.jmallus.guidage.extension.DashboardModels
import io.github.jmallus.guidage.extension.FieldModels
import io.github.jmallus.guidage.extension.GuidageModels
import io.github.jmallus.guidage.extension.LevelModels
import io.github.jmallus.guidage.extension.RoadSource
import io.github.jmallus.guidage.karoo.GuidanceSnapshot
import io.github.jmallus.guidage.karoo.RideData
import io.github.jmallus.guidage.karoo.RiderLocation
import io.github.jmallus.guidage.settings.GuidageSettings
import io.github.jmallus.guidage.ui.DashboardModel
import io.github.jmallus.guidage.ui.DashboardRenderer
import io.github.jmallus.guidage.ui.FieldPalette
import io.github.jmallus.guidage.ui.GuidageModel
import io.github.jmallus.guidage.ui.GuidageRenderer
import io.github.jmallus.guidage.ui.LevelRenderer
import io.github.jmallus.guidage.ui.PreviewData
import io.github.jmallus.guidage.ui.ProfileRenderer

/**
 * Le tableau de bord de l'extension, joué sur une sortie simulée.
 *
 * Il ne redessine rien : il assemble l'état d'une sortie fictive puis appelle le **vrai**
 * constructeur de modèle et le **vrai** rendu, ceux-là mêmes que le champ Karoo exécute sur
 * l'appareil. Ce qu'on voit ici n'est donc pas une seconde écriture de l'affichage — le
 * défaut connu des planches, portées en JavaScript — mais le code qui partira dans l'APK.
 *
 * Ce qu'il ne simule pas : la chaîne karoo-ext elle-même (souscriptions, aplatissement des
 * flux, cadence de rafraîchissement du système) et la carte hors ligne réelle, remplacée par
 * un décor engendré. Tout le reste — mise en page, couleurs, zones, couloir, chevrons,
 * bandeau de côte — est celui de l'appareil.
 */
class Simulateur(
    private val context: Context,
    /** Le jour de la sortie fictive ; l'heure de départ s'en déduit, voir [departMillis]. */
    private val jourMillis: Long = JOUR_PAR_DEFAUT,
) {
    val sortie = SortieSimulee(PreviewData.route)

    /**
     * Le fond de carte engendré, à qui l'on donne le tracé.
     *
     * Sans lui, le décor ne croise l'itinéraire qu'aux carrefours et les rayures de chemin
     * de la minicarte ne se déclenchent jamais : la voie que le parcours emprunte doit
     * exister sur la carte, comme elle existe sur la vraie.
     */
    private val decor = DecorSimule(PreviewData.location.position, PreviewData.route.path)

    /**
     * Zones d'effort, empruntées aux relevés de l'aperçu.
     *
     * Sans zones réglées, les aplats de couleur de la vitesse et de la puissance disparaissent :
     * le simulateur ne montrerait alors qu'une moitié de ce que voit un coureur équipé.
     */
    private val zones by lazy { PreviewData.rideSamples(departMillis).first() }

    /** Portée de la minicarte, que l'appui sur le champ fait tourner sur l'appareil. */
    var portee: MapZoom = MapZoom.NEAR

    /** Carte ou profil, comme le réglage de l'extension. */
    var zone: GuidanceZoneType = GuidanceZoneType.MAP

    /**
     * Un groupe à un seul plateau, comme la plupart des vélos de gravel : le peigne avant
     * disparaît alors des schémas. `./gradlew :app:simulateur -Pguidage.mono=1`
     */
    var monoPlateau: Boolean = System.getProperty(PROPRIETE_MONO) != null

    /** Pour voir le chemin de rejointe, comme lorsque le Karoo décroche de l'itinéraire. */
    var horsItineraire: Boolean = false

    private val source = object : RoadSource {
        override fun roads(position: GeoPoint?, radiusMeters: Double): List<RoadSegment> =
            position?.let { decor.autour(it, radiusMeters) }.orEmpty()

        /** Le décor est toujours là : il n'y a jamais rien à expliquer au coureur. */
        override fun notice(context: Context, position: GeoPoint?): String? = null
    }

    /**
     * L'allure du coureur fictif, apprise par le vrai code d'apprentissage.
     *
     * Le banc d'essai ne fabrique pas une allure toute faite : il rejoue la sortie pas à
     * pas dans [PaceLearner], comme le ferait l'appareil. C'est ce qui permet d'y voir ce
     * qu'on veut y voir — le libellé d'arrivée sans sa marge pendant les trois premières
     * minutes de sortie, puis avec, et la marge qui se resserre en approchant.
     *
     * L'apprentissage n'avance que par pas entiers : l'état ne dépend alors que du nombre
     * de pas franchis, et non du rythme auquel les images sont demandées.
     */
    private val apprentissage = PaceLearner()
    private var appriseJusqua = 0.0

    /**
     * L'instant de départ de la sortie fictive, dont se déduisent toutes les heures affichées.
     *
     * Elle partait à neuf heures moins le quart, et le tableau de bord n'avait alors qu'un
     * « oui » à dix heures de marge à montrer au pied de l'écran. Elle part donc le soir, à
     * l'heure qui place l'arrivée estimée de l'instant de capture quelques minutes avant le
     * coucher : c'est là que le verdict se joue, et c'est ce que les images de contrôle
     * doivent montrer. L'instant reste fixe d'une exécution à l'autre — le jour est une
     * constante, le coucher s'en déduit, et l'allure de la sortie fictive ne change pas.
     *
     * Déclaré après l'apprentissage de l'allure, dont le calcul se sert : les propriétés
     * s'initialisent dans l'ordre du fichier.
     */
    private val departMillis: Long = departLeSoir()

    private fun departLeSoir(): Long {
        val secondes = sortie.duree * PART_NUIT
        val instant = sortie.a(secondes)
        val attendu = Pacing.arrival(
            pace = allure(secondes),
            terrain = Pacing.terrain(PreviewData.route.profile, instant.distance, instant.distanceRestante),
        )?.seconds ?: 0.0
        val coucher = Sun.next(PreviewData.location.position, jourMillis)!!.sunsetMillis
        return coucher - ((secondes + attendu) * 1_000).toLong() - AVANCE_NUIT_MS
    }

    private fun allure(secondes: Double): LearnedPace {
        if (secondes < appriseJusqua) {
            apprentissage.reset()
            appriseJusqua = 0.0
        }
        while (appriseJusqua + PAS_APPRENTISSAGE <= secondes) {
            val instant = sortie.a(appriseJusqua + PAS_APPRENTISSAGE)
            // La puissance compte autant que la vitesse : c'est d'elle que le champ « Budget
            // d'effort » tire ses kilojoules, et sans capteur il n'affiche rien du tout.
            apprentissage.observe(
                PAS_APPRENTISSAGE,
                instant.vitesse,
                instant.pente,
                instant.puissance,
            )
            appriseJusqua += PAS_APPRENTISSAGE
        }
        return apprentissage.pace
    }

    /**
     * L'état de la sortie à cet instant, tel que l'extension le recevrait du Karoo.
     *
     * Les trois champs graphiques en partent tous : ils doivent montrer le même instant, sinon
     * les comparer n'apprend rien — et c'est pour les comparer qu'ils sont côte à côte.
     */
    private fun instantane(secondes: Double): GuidanceSnapshot {
        val instant = sortie.a(secondes)
        val maintenant = departMillis + (secondes * 1_000).toLong()
        // Ce que le Karoo rapporte arrive en retard : la position et la distance restante sont
        // celles d'il y a [RiderLocation.RETARD_CHAINE_MS]. Le simulateur les retarde d'autant,
        // de sorte que les champs montrent ce qu'ils montreront en roulant — et que le
        // rattrapage le long du tracé ait, comme sur l'appareil, quelque chose à rattraper.
        val rapporte = sortie.a((secondes - RiderLocation.RETARD_CHAINE_MS / 1_000.0).coerceAtLeast(0.0))
        val etat = GuidanceState(
            route = PreviewData.route.copy(rejoinPath = rejointe(instant)),
            distanceAlongRoute = rapporte.distance + ecartTrace,
            distanceRemaining = rapporte.distanceRestante,
            currentGrade = instant.pente,
        )
        return GuidanceSnapshot(
            state = etat,
            units = Units.METRIC,
            location = RiderLocation(rapporte.position, rapporte.cap, receivedAtMillis = maintenant),
            speed = rapporte.vitesse,
        )
    }

    /**
     * Le chemin de rejointe, quand on a décroché : une boucle qui part du coureur, s'écarte
     * perpendiculairement à son cap, et revient sur l'itinéraire un peu plus loin.
     *
     * Le vrai vient du Karoo, qui le calcule sur ses cartes ; celui-ci n'a qu'à ressembler à
     * un détour pour qu'on juge du dessin — un trait rouge qui quitte le bleu et le rejoint.
     */
    private fun rejointe(instant: InstantSortie): List<GeoPoint> {
        if (!horsItineraire) return emptyList()
        val retour = sortie.a((instant.secondes + REJOINTE_SECONDES).coerceAtMost(sortie.duree))
        val ecart = Geo.advance(instant.position, instant.cap + 90.0, REJOINTE_ECART_METRES)
        return listOf(instant.position, ecart, Geo.advance(ecart, instant.cap, REJOINTE_ECART_METRES), retour.position)
    }

    private fun reglages() = GuidageSettings(guidanceZone = zone, mapZoom = portee)

    /** Le champ « Profil à venir », avec son échelle comprimée au loin. */
    fun imageProfil(
        secondes: Double,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR_PROFIL,
    ): Bitmap = ProfileRenderer.render(
        largeur,
        hauteur,
        FieldModels.profile(context, instantane(secondes), reglages(), preview = false),
        FieldPalette.of(context),
    )

    /** Le champ « Profil de montée » : le bandeau du tableau de bord, seul. */
    fun imageMontee(
        secondes: Double,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR_PROFIL,
    ): Bitmap = ProfileRenderer.render(
        largeur,
        hauteur,
        DashboardModels.profileBand(
            context, instantane(secondes), reglages(), preview = false,
            rideData = releve(secondes),
            nowMillis = departMillis + (secondes * 1_000).toLong(),
        ),
        FieldPalette.of(context),
    )

    /**
     * Maquette : le profil de montée réparti sur deux champs empilés, « haut » et « bas ».
     *
     * Les deux champs dessineraient le même profil sur un canevas fictif couvrant les deux
     * emplacements et l'écart qui les sépare ; chacun n'en garderait que sa part. C'est ce que
     * fait cette maquette : un rendu à la hauteur totale, découpé ensuite. La bande d'écart
     * n'appartient à aucun champ — c'est le Karoo qui la peint — et la courbe y est perdue.
     */
    fun imageMonteeScindee(
        secondes: Double,
        hauteurHaut: Int = HAUTEUR_PROFIL,
        hauteurBas: Int = HAUTEUR_PROFIL,
        ecart: Int = ECART_CHAMPS,
    ): Pair<Bitmap, Bitmap> {
        val entier = imageMontee(secondes, hauteur = hauteurHaut + ecart + hauteurBas)
        val haut = Bitmap.createBitmap(entier, 0, 0, LARGEUR, hauteurHaut)
        val bas = Bitmap.createBitmap(entier, 0, hauteurHaut + ecart, LARGEUR, hauteurBas)
        return haut to bas
    }

    /**
     * Les deux moitiés telles que la page les montrerait, l'écart marqué d'un gris neutre
     * pour qu'on voie où passe la couture.
     */
    fun imageMonteeScindeeSurPage(secondes: Double, ecart: Int = ECART_CHAMPS): Bitmap {
        val (haut, bas) = imageMonteeScindee(secondes, ecart = ecart)
        val page = Bitmap.createBitmap(LARGEUR, haut.height + ecart + bas.height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(page)
        canvas.drawBitmap(haut, 0f, 0f, null)
        canvas.drawRect(
            0f, haut.height.toFloat(), LARGEUR.toFloat(), (haut.height + ecart).toFloat(),
            android.graphics.Paint().apply { color = 0xFF5A5D60.toInt() },
        )
        canvas.drawBitmap(bas, 0f, (haut.height + ecart).toFloat(), null)
        return page
    }

    /**
     * La côte en cours, telle que le Karoo la rapporterait.
     *
     * Le bandeau de côte du tableau de bord s'y adosse : sans elle il ne passerait jamais en
     * montée au banc d'essai.
     */
    private fun montee(distance: Double): ClimbProgress {
        val status = Guidance.climbStatus(PreviewData.route, distance) ?: return ClimbProgress.NONE
        if (!status.onClimb) return ClimbProgress.NONE
        return ClimbProgress(
            distanceFromBottom = distance - status.climb.startDistance,
            distanceToTop = status.distanceToTop,
            elevationToTop = status.elevationToTop,
            totalElevation = status.climb.totalElevation,
            number = status.number,
            totalClimbs = status.totalClimbs,
        )
    }

    /** Les relevés de la sortie fictive, tels que le Karoo les rapporterait. */
    private fun releve(secondes: Double): RideData {
        val instant = sortie.a(secondes)
        val maintenant = departMillis + (secondes * 1_000).toLong()
        return RideData(
            speed = instant.vitesse,
            averageSpeed = instant.vitesseMoyenne,
            power = instant.puissance,
            energyOutput = instant.energie,
            heartRate = instant.cardiaque,
            cadence = instant.cadence,
            grade = instant.pente,
            // Ce que le Karoo moyenne sur trente secondes ; ici l'instant suffit à juger l'affichage.
            verticalSpeed = instant.vitesse * instant.pente / 100.0,
            distance = instant.distance + detourMetres,
            distanceRemaining = instant.distanceRestante,
            arrivalTime = arrivee(instant, maintenant),
            // Une matinée tempérée : seul le Tableau Edge l'affiche.
            temperature = 18.0,
            drivetrain = if (monoPlateau) {
                instant.transmission.copy(front = 1, frontCount = 1, frontTeeth = MONO_PLATEAU_DENTS)
            } else {
                instant.transmission
            },
            onRoute = !horsItineraire,
            powerZones = zones.powerZones,
            heartRateZones = zones.heartRateZones,
            pace = allure(secondes),
            climb = montee(instant.distance),
            level = bilan(secondes),
        )
    }

    /**
     * Le bilan de la sortie fictive, tenu comme le Karoo le tient.
     *
     * L'appareil publie ces cumuls ; le banc d'essai doit donc les fabriquer, faute de quoi
     * les six cases de bilan ne montreraient que leurs messages d'attente. Ils sont accumulés
     * pas à pas et non recalculés à chaque image : les images se demandent dans le désordre —
     * la frise du simulateur saute où elle veut — et repartir de zéro chaque fois rendrait la
     * fenêtre inutilisable au bout de quelques minutes de sortie simulée.
     */
    private val cumuls = CumulsSortie()

    private fun bilan(secondes: Double): RideLevel {
        if (secondes < cumuls.jusqua) cumuls.reset()
        while (cumuls.jusqua + PAS_BILAN <= secondes) {
            val instant = sortie.a(cumuls.jusqua + PAS_BILAN)
            cumuls.ajouter(PAS_BILAN, instant, zones.heartRateZones)
        }
        val distance = sortie.a(secondes).distance
        val profil = PreviewData.route.profile
        return cumuls.niveau(
            elevationGain = profil?.ascentBetween(0.0, distance) ?: 0.0,
            elevationRemaining = profil?.let { it.ascentBetween(distance, it.totalDistance) } ?: 0.0,
        )
    }

    /**
     * Une case de bilan, à la taille qu'elle a sur une page qui en porte dix.
     *
     * Le Karoo découpe l'écran sur une grille de soixante : six cases font deux colonnes de
     * trois, soit une demi-largeur sur un tiers de hauteur — la page du coureur.
     */
    fun imageBilan(
        variante: Bilan,
        secondes: Double,
        largeur: Int = LARGEUR_BILAN,
        hauteur: Int = HAUTEUR_BILAN,
    ): Bitmap = LevelRenderer.render(
        context,
        largeur,
        hauteur,
        LevelModels.build(
            context,
            variante,
            instantane(secondes),
            releve(secondes),
            preview = false,
            nowMillis = departMillis + (secondes * 1_000).toLong(),
        ),
        FieldPalette.of(context),
    )

    fun modele(secondes: Double): DashboardModel {
        val maintenant = departMillis + (secondes * 1_000).toLong()
        return DashboardModels.build(
            context = context,
            snapshot = instantane(secondes),
            rideData = releve(secondes),
            settings = reglages(),
            preview = false,
            roadSource = source,
            nowMillis = maintenant,
        )
    }

    /**
     * Ce que le coureur a roulé hors de l'itinéraire (m) : son compteur avance d'autant sur
     * la distance le long de la trace, comme après un détour.
     */
    var detourMetres: Double = 0.0

    /**
     * L'écart entre la distance le long de l'itinéraire annoncée par le Karoo et celle du tracé
     * géométrique (m). Sur l'appareil, les deux divergent au fil de la sortie — le tracé décodé
     * n'a pas tout à fait la longueur annoncée — ; la sortie fictive, elle, les a égales.
     */
    var ecartTrace: Double = 0.0

    fun image(
        secondes: Double,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR,
    ): Bitmap = DashboardRenderer.render(context, largeur, hauteur, modele(secondes))

    /** Le tableau de bord en version gravel, au même instant. */
    fun imageGravel(
        secondes: Double,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR,
    ): Bitmap = DashboardRenderer.renderGravel(
        context, largeur, hauteur,
        DashboardModels.build(
            context = context,
            snapshot = instantane(secondes),
            rideData = releve(secondes),
            settings = reglages(),
            preview = false,
            roadSource = source,
            nowMillis = departMillis + (secondes * 1_000).toLong(),
            gravel = true,
        ),
    )

    /** Le Tableau Edge, clair ou sombre, au même instant. */
    fun imageEdge(
        secondes: Double,
        sombre: Boolean,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR,
    ): Bitmap = EdgeRenderer.render(context, largeur, hauteur, modeleEdge(secondes), sombre)

    /** Ride compact, à [secondes] de la sortie, à la taille de son emplacement. */
    fun imageCompact(
        secondes: Double,
        sombre: Boolean,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR_COMPACT,
    ): Bitmap = CompactRenderer.render(
        context, largeur, hauteur,
        CompactModels.build(
            context = context,
            snapshot = instantane(secondes),
            rideData = releve(secondes),
            settings = reglages(),
            preview = false,
            nowMillis = departMillis + (secondes * 1_000).toLong(),
        ),
        sombre,
    )

    /**
     * Le Tableau Edge tel que le sélecteur de champs le fait défiler, un modèle par relevé :
     * en aperçu, comme sur l'appareil quand aucun itinéraire n'est en cours.
     */
    fun modelesEdgeApercu(): List<EdgeModel> = PreviewData.edgeSamples(departMillis).map {
        EdgeModels.build(context, GuidanceSnapshot(), it, reglages(), preview = true, nowMillis = departMillis)
    }

    /**
     * Le Tableau Edge à [secondes] de la sortie.
     *
     * [deniveleDuKaroo] remplace le D+ restant que publie le Karoo : il le donne à zéro sur
     * certains itinéraires, toute la sortie durant, et c'est ce cas-là qu'il faut pouvoir rejouer.
     * [sansClimbPro] fait taire le ClimbPro du Karoo : une côte de l'itinéraire qu'il n'annonce pas.
     */
    fun modeleEdge(secondes: Double, deniveleDuKaroo: Double? = null, sansClimbPro: Boolean = false): EdgeModel {
        val releve = releve(secondes).let { r ->
            if (deniveleDuKaroo == null) r else r.copy(level = r.level.copy(elevationRemaining = deniveleDuKaroo))
        }.let { r -> if (sansClimbPro) r.copy(climb = ClimbProgress.NONE) else r }
        return EdgeModels.build(
            context = context,
            snapshot = instantane(secondes),
            rideData = releve,
            settings = reglages(),
            preview = false,
            nowMillis = departMillis + (secondes * 1_000).toLong(),
        )
    }

    /** Le tableau de guidage, au même instant que le tableau de bord. */
    fun modeleGuidage(secondes: Double): GuidageModel = GuidageModels.build(
        context = context,
        snapshot = instantane(secondes),
        rideData = releve(secondes),
        settings = reglages(),
        preview = false,
        roadSource = source,
        nowMillis = departMillis + (secondes * 1_000).toLong(),
    )

    fun imageGuidage(
        secondes: Double,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR,
    ): Bitmap = GuidageRenderer.render(largeur, hauteur, modeleGuidage(secondes))

    /**
     * Le tableau de guidage sur une scène posée à la main : un tracé et ses voies, le coureur
     * à [along] mètres, la pente [pente].
     *
     * La sortie fictive suit un tracé dont le décor est engendré au hasard : ses carrefours
     * tombent où ils peuvent, et ses descentes ne tournent pas en lacets. Pour juger le schéma
     * d'un carrefour ou les cartes d'une descente, il faut les faire exister — c'est tout ce
     * que fait la scène. Le modèle et le dessin restent les vrais.
     */
    fun imageScene(
        path: List<GeoPoint>,
        voies: List<RoadSegment>,
        along: Double,
        profil: io.github.jmallus.guidage.core.ElevationProfile?,
        pente: Double?,
        releve: RideData,
        largeur: Int = LARGEUR,
        hauteur: Int = HAUTEUR,
    ): Bitmap {
        val longueur = Geo.length(path)
        val route = io.github.jmallus.guidage.core.Route("scène", longueur, profil, path = path)
        val ici = Geo.pointAt(path, along)!!
        val cap = Geo.bearing(ici, Geo.pointAt(path, along + 10.0)!!)
        val snapshot = GuidanceSnapshot(
            state = GuidanceState(route, along, longueur - along, pente),
            units = Units.METRIC,
            // La marque est avancée du retard de la chaîne GPS, comme sur l'appareil : le
            // coureur se trouve un peu au-delà de [along], d'autant plus qu'il va vite.
            location = RiderLocation(ici, cap, receivedAtMillis = departMillis),
            speed = releve.speed,
        )
        val scene = object : RoadSource {
            override fun roads(position: GeoPoint?, radiusMeters: Double): List<RoadSegment> = voies
            override fun notice(context: Context, position: GeoPoint?): String? = null
        }
        val modele = GuidageModels.build(
            context, snapshot, releve, reglages(), preview = false,
            roadSource = scene, nowMillis = departMillis,
        )
        return GuidageRenderer.render(largeur, hauteur, modele)
    }

    /** Des relevés plausibles, aux zones du coureur fictif. */
    fun releveScene(vitesse: Double, puissance: Double, cardiaque: Double, pente: Double): RideData = RideData(
        speed = vitesse,
        averageSpeed = 7.5,
        power = puissance,
        heartRate = cardiaque,
        grade = pente,
        distanceRemaining = 42_600.0,
        powerZones = zones.powerZones,
        heartRateZones = zones.heartRateZones,
    )

    /** Heure d'arrivée estimée : ce qui reste, à la moyenne tenue jusque-là. */
    private fun arrivee(instant: InstantSortie, maintenant: Long): Double {
        val moyenne = instant.vitesseMoyenne.coerceAtLeast(1.0)
        return maintenant + instant.distanceRestante / moyenne * 1_000.0
    }

    companion object {
        /** Pas d'apprentissage de l'allure (s). */
        private const val PAS_APPRENTISSAGE = 2.0

        /**
         * Pas d'accumulation du bilan (s).
         *
         * Sous les dix secondes que [io.github.jmallus.guidage.core.ZoneClock] accepte :
         * au-delà, l'horloge écarterait chaque pas comme un trou dans les mesures et le temps
         * par zone resterait obstinément vide.
         */
        private const val PAS_BILAN = 5.0

        /**
         * L'instant de la sortie sur lequel l'heure de départ est calée : le même que celui
         * des captures, pour que les images de contrôle montrent le verdict serré.
         */
        private const val PART_NUIT = 0.25

        /** L'avance de l'arrivée moyenne sur le coucher à cet instant-là (ms) : huit minutes. */
        private const val AVANCE_NUIT_MS = 8 * 60_000L

        /** De combien le détour simulé s'écarte du tracé, et où il le rejoint. */
        private const val REJOINTE_ECART_METRES = 120.0
        private const val REJOINTE_SECONDES = 45.0

        /**
         * La largeur laissée au champ.
         *
         * Deux points de moins que les quatre cent quatre-vingts de l'écran : le système
         * garde un liseré de chaque côté.
         */
        const val LARGEUR = 478

        /**
         * La hauteur laissée au champ, bandeau d'état déduit.
         *
         * L'écran fait huit cents points, mais le Karoo en garde cent cinquante-huit en haut
         * pour l'heure et la batterie : le champ n'a jamais toute la hauteur, et il s'en faut
         * de près d'un cinquième. Sur l'appareil la question ne se pose pas —
         * `ViewConfig.viewSize` donne la place réellement allouée, et le rendu s'y ajuste.
         * Ici il faut la connaître, et le banc d'essai l'a longtemps ignorée : il montrait
         * une mise en page plus haute que la vraie, donc des rangs plus espacés et des
         * chiffres plus grands que ce qu'on lira en roulant.
         *
         * Six cent quarante-deux est un relevé, non une estimation : c'est ce que le Karoo 3
         * a répondu à un champ plein écran, lu dans la carte « Place allouée au champ » de
         * l'écran de configuration. La propriété reste, pour un autre appareil ou un autre
         * gabarit de page : `./gradlew :app:simulateur -Pguidage.hauteur=744`
         */
        val HAUTEUR: Int =
            System.getProperty(PROPRIETE_HAUTEUR)?.toIntOrNull()?.takeIf { it > 0 } ?: HAUTEUR_CHAMP

        /** La hauteur relevée sur l'appareil pour un champ occupant toute la grille. */
        private const val HAUTEUR_CHAMP = 642

        /**
         * La hauteur du profil à venir, déduite de la grille et non relevée.
         *
         * Le Karoo découpe l'écran sur une grille de soixante : un champ pleine largeur sur un
         * quart de hauteur vaut 60 × 15. La valeur s'en déduit de la seule mesure qu'on ait —
         * les 478 × 642 du plein écran — et c'est donc une approximation, à la différence de
         * celle-là.
         *
         * La relever ne coûte rien : poser le champ sur une page, l'ouvrir, et lire la carte
         * « Place allouée au champ » de l'application, qui note chaque champ graphique
         * séparément.
         */
        val HAUTEUR_PROFIL: Int = HAUTEUR / 4

        /**
         * L'écart entre deux champs empilés, pour la maquette du profil scindé.
         *
         * **Non relevé** : c'est une supposition, à remplacer par la différence entre le haut du
         * champ du bas et le bas du champ du haut, lue sur l'appareil.
         */
        const val ECART_CHAMPS: Int = 4

        /**
         * La hauteur de Ride compact : 478 × 192, relevée sur le Karoo 3 du coureur, en roulant,
         * pour un emplacement de 60 × 18 sur la grille. Le Karoo impose cette taille.
         */
        const val HAUTEUR_COMPACT: Int = 192

        /**
         * Une case de bilan, à la taille relevée sur le Karoo 3 du coureur : 238 × 126.
         *
         * Elle était estimée à une demi-largeur sur un tiers de hauteur, 239 × 214, presque
         * carrée : le Karoo ne donne jamais cette forme à un champ, et les cases composées
         * pour elle étaient illisibles une fois posées sur l'appareil. La carte « Place
         * allouée au champ » de l'application a donné la vraie.
         */
        const val LARGEUR_BILAN: Int = 238
        const val HAUTEUR_BILAN: Int = 126

        /** Les cases de chaque page de bilan, dans l'ordre où le coureur les a posées. */
        val PAGES_BILAN: List<List<Bilan>> = Bilan.entries.chunked(6)

        /**
         * Le corps que le Karoo emploie lui-même pour un champ numérique de cette taille.
         *
         * Il ne sert encore à rien dans le rendu : il est noté ici parce que c'est la seule
         * référence typographique qui vienne de l'appareil, et non d'une maquette.
         */
        const val CORPS_NATIF_SP = 96

        const val PROPRIETE_HAUTEUR = "guidage.hauteur"

        const val PROPRIETE_MONO = "guidage.mono"

        /** La denture du plateau unique simulé. */
        private const val MONO_PLATEAU_DENTS = 40

        /**
         * Un mardi de septembre — l'instant est le matin, l'heure de départ s'en déduit le soir.
         *
         * Le jour est fixe et non « aujourd'hui » : l'heure d'arrivée affichée fait partie de
         * ce qu'on juge, et une image de contrôle qui change d'heure à chaque exécution ne se
         * compare plus à la précédente.
         */
        const val JOUR_PAR_DEFAUT = 1_757_487_600_000L
    }
}
