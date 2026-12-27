package io.github.jmallus.guidage.sim

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import io.github.jmallus.guidage.core.ElevationProfile
import io.github.jmallus.guidage.core.Geo
import io.github.jmallus.guidage.core.GeoPoint
import io.github.jmallus.guidage.core.GuidanceZoneType
import io.github.jmallus.guidage.core.MapZoom
import io.github.jmallus.guidage.core.ProfilePoint
import io.github.jmallus.guidage.core.map.RoadKind
import io.github.jmallus.guidage.core.map.RoadSegment
import io.github.jmallus.guidage.core.map.RoadSurface
import io.github.jmallus.guidage.extension.Bilan
import io.github.jmallus.guidage.karoo.RiderLocation
import io.github.jmallus.guidage.ui.CentreGuidage
import io.github.jmallus.guidage.ui.EdgeRenderer
import io.github.jmallus.guidage.ui.FieldPalette
import io.github.jmallus.guidage.ui.KarooColors
import io.github.jmallus.guidage.ui.PreviewData
import io.github.jmallus.guidage.ui.ProfileRenderer
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Le simulateur de bureau, et le contrôle qui le tient droit.
 *
 * Le mode graphique est **natif** et non hérité : c'est ce qui fait que le dessin passe par
 * le vrai Skia d'Android plutôt que par des ébauches vides. La différence n'est pas de
 * finesse mais de nature — en mode hérité, `Paint.getFillPath` ne rend rien et les chevrons
 * disparaîtraient sans que rien ne signale la perte.
 *
 * La langue est le **français**, celle des ressources par défaut du projet. Sans cette
 * mention, Robolectric se dit en anglais et le banc d'essai affiche les libellés de
 * `values-en` : on juge alors la mise en page sur « LAST RESUPPLY BEFORE » quand l'appareil
 * écrira « DERNIER RAVITAILLEMENT AVANT », qui est la moitié plus long. C'est la longueur du
 * texte qui décide des tailles, et donc de tout ce qu'on regarde ici.
 *
 * Le thème est **sombre**, celui du Karoo en sortie. Ce n'est pas un goût : le tableau de
 * bord ne peint pas son fond — il arrive transparent, posé par le Karoo sur le sien — et
 * choisit ses encres d'après le thème du système. Sans cette mention, Robolectric se dit en
 * thème clair et le champ écrit ses chiffres en presque noir sur un écran noir.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "fr-rFR-night")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SimulateurTest {

    private val context get() = RuntimeEnvironment.getApplication()

    /* ------------------------------------------------------------- la sortie */

    @Test
    fun `la sortie simulee parcourt l'itineraire du depart a l'arrivee`() {
        val sortie = SortieSimulee(PreviewData.route)

        assertTrue("une sortie de trente-deux kilomètres dure plus d'une demi-heure", sortie.duree > 1_600)
        assertEquals(0.0, sortie.a(0.0).distance, 1.0)
        assertEquals(sortie.distanceTotale, sortie.a(sortie.duree).distance, 1.0)

        var precedente = -1.0
        var pas = 0.0
        while (pas <= sortie.duree) {
            val instant = sortie.a(pas)
            assertTrue("la distance recule à $pas s", instant.distance >= precedente)
            assertTrue("vitesse nulle à $pas s", instant.vitesse > 0.0)
            assertTrue("cap hors bornes à $pas s : ${instant.cap}", instant.cap in 0.0..360.0)
            precedente = instant.distance
            pas += 15.0
        }
    }

    @Test
    fun `le coureur monte moins vite qu'il ne descend`() {
        val sortie = SortieSimulee(PreviewData.route)
        // Le raidillon de l'itinéraire d'aperçu est entre les kilomètres 3 et 4, à douze
        // pour cent ; la descente qui suit son sommet est vers le kilomètre 6,5.
        val montee = instantA(sortie, 3_500.0)
        val descente = instantA(sortie, 6_500.0)

        assertTrue("la pente de la montée vaut ${montee.pente} %", montee.pente > 2.0)
        assertTrue("la pente de la descente vaut ${descente.pente} %", descente.pente < -1.0)
        assertTrue(
            "monter à ${montee.vitesse} m/s et descendre à ${descente.vitesse} m/s",
            montee.vitesse < descente.vitesse,
        )
    }

    @Test
    fun `la frequence cardiaque suit l'effort avec retard`() {
        val sortie = SortieSimulee(PreviewData.route)
        // Le faux plat du départ, puis le raidillon. Le kilomètre 2,3 ne conviendrait pas
        // pour le premier : la côte est annoncée à partir de 2,4, mais le terrain s'y dresse
        // déjà à neuf pour cent — plus qu'au kilomètre 4,5, où elle s'assagit.
        val avant = instantA(sortie, 800.0)
        val dansLaCote = instantA(sortie, 3_500.0)

        assertTrue(
            "le cœur passe de ${avant.cardiaque} à ${dansLaCote.cardiaque}",
            dansLaCote.cardiaque > avant.cardiaque + 5,
        )
        assertTrue("fréquence invraisemblable : ${dansLaCote.cardiaque}", dansLaCote.cardiaque < 200)
    }

    /**
     * Le rang du pignon engagé et sa denture disent la même chose.
     *
     * Les deux sont lus par le schéma de la case des vitesses : le rang allume une barre, la
     * denture s'écrit dessous. Rangés à l'envers l'un de l'autre, les deux se contredisent —
     * la barre du grand pignon s'allume et « ×11 » s'écrit — sans que rien ne plante. Ce
     * contrôle relie donc le rang aux dents, dans le sens que dessine le tableau de bord :
     * le n° 1 est le grand pignon.
     */
    @Test
    fun `le pignon engage porte bien la denture annoncee`() {
        val profil = ProfilCoureur()
        val sortie = SortieSimulee(PreviewData.route, profil)

        assertEquals(
            "le pignon n° 1 doit être le plus grand",
            profil.pignons.max(),
            profil.pignons.first(),
        )
        assertEquals(
            "le plateau n° 1 doit être le plus petit",
            profil.plateaux.min(),
            profil.plateaux.first(),
        )

        var rangsVus = 0
        var pas = 0.0
        while (pas <= sortie.duree) {
            val transmission = sortie.a(pas).transmission
            val rangArriere = requireNotNull(transmission.rear) { "pas de pignon à $pas s" }
            val rangAvant = requireNotNull(transmission.front) { "pas de plateau à $pas s" }
            assertEquals(
                "à $pas s, le pignon n° $rangArriere n'a pas la denture annoncée",
                profil.pignons[rangArriere - 1],
                transmission.rearTeeth,
            )
            assertEquals(
                "à $pas s, le plateau n° $rangAvant n'a pas la denture annoncée",
                profil.plateaux[rangAvant - 1],
                transmission.frontTeeth,
            )
            rangsVus++
            pas += 15.0
        }
        assertTrue("aucun rapport relevé", rangsVus > 10)
    }

    /* --------------------------------------------------------------- le décor */

    @Test
    fun `le decor rend les memes voies a chaque appel`() {
        val decor = DecorSimule(PreviewData.location.position)
        val centre = PreviewData.location.position

        val premier = decor.autour(centre, 800.0)
        val second = decor.autour(centre, 800.0)

        assertTrue("le décor ne compte que ${premier.size} tronçons", premier.size > 20)
        assertEquals("le décor change d'un appel à l'autre", premier, second)
    }

    /* --------------------------------------------------------------- le rendu */

    /**
     * Le simulateur peint avec les encres du thème sombre.
     *
     * Le tableau de bord arrive transparent : le Karoo le pose sur son propre fond, noir en
     * sortie, et les encres se choisissent d'après le thème du système. Un banc d'essai qui
     * se croirait en plein jour écrirait ses chiffres en presque noir sur ce noir-là — non
     * pas illisibles au point qu'on crie à la panne, mais gris, ternes, faux. C'est arrivé.
     */
    @Test
    fun `le banc d'essai peint comme le Karoo en sortie`() {
        val palette = FieldPalette.of(context)

        assertEquals("les valeurs ne sont pas en blanc", 0xFFFFFFFF.toInt(), palette.textPrimary)
    }

    /**
     * Les libellés et leurs icônes portent le bleu que le système leur impose.
     *
     * « Powder Blue must be used for label and icon » — c'est une des quatre couleurs que le
     * fichier de Hammerhead donne comme obligatoires, et non recommandées. L'icône a longtemps
     * été verte ici : d'un vert de la colonne UI Green, que le même fichier proscrit dans les
     * champs de données. Deux fautes d'un coup, dans la couleur et dans le rôle.
     */
    @Test
    fun `les titres et leurs icones portent le bleu du systeme`() {
        val palette = FieldPalette.of(context)

        assertEquals("le libellé n'est pas en Powder Blue", KarooColors.POWDER_BLUE, palette.textSecondary)
        assertEquals("l'icône n'est pas en Powder Blue", KarooColors.POWDER_BLUE, palette.iconTint)
        assertEquals("l'erreur n'est pas en UI Red", KarooColors.UI_RED, FieldPalette.REJOIN)
    }

    /**
     * Aucune couleur vive ne se pose sur le tableau de bord hors des aplats de zone.
     *
     * Le rapport engagé a porté un instant le vert que le système réserve à la donnée vive.
     * Il est revenu au blanc des valeurs : le contour porte déjà toute la distinction — creux
     * partout, plein à un seul endroit — et l'écran compte assez de signaux colorés avec les
     * sept aplats de zone. Le contrôle garde trace de cette décision : que ce vert réapparaisse
     * quelque part et il faudra l'avoir voulu.
     */
    @Test
    fun `le tableau de bord ne porte pas le vert des donnees vives`() {
        val simulateur = Simulateur(context)
        val image = simulateur.image(simulateur.sortie.duree * 0.3)

        var verts = 0
        for (pixel in pixelsDe(image)) if (pixel == KarooColors.HIGH_VIS_GREEN) verts++

        assertEquals("le vert vif se pose sur $verts pixels", 0, verts)
    }

    /**
     * La virgule de la vitesse ne descend pas sur le filet du dessous.
     *
     * Sur l'appareil, la vitesse remplit la hauteur de sa case, et la virgule — qui descend
     * sous la ligne des chiffres — mordait sur le filet. À la taille de référence, la taille
     * plafonnée des chiffres laissait de la marge et cachait le défaut : le contrôle passe
     * donc aussi par des champs plus bas et plus larges, où la hauteur commande.
     */
    @Test
    fun `la virgule de la vitesse reste dans sa case`() {
        val simulateur = Simulateur(context)
        val modele = simulateur.modeleEdge(simulateur.sortie.duree * 0.3).copy(vitesse = "47,1")
        for ((w, h) in listOf(478 to 642, 478 to 560, 478 to 480, 600 to 642, 640 to 560)) {
            // Clair : son fond est peint, l'encre noire s'y distingue sans ambiguïté.
            val image = EdgeRenderer.render(context, w, h, modele, sombre = false)
            val k = minOf(w / 478f, h / 642f)
            val pad = 4f * k
            val gap = 16f * k
            val largeur = w - 2 * pad
            val largeurVitesse = largeur - largeur * 38 / 100 - gap
            val basCase = pad + (h - 2 * pad - 3 * gap) * 5 / 21
            // Entre le bas de la case et le filet, qui est au milieu de l'espace.
            val lignes = (basCase.toInt() + 1)..(basCase + gap / 2 - maxOf(2f * k, 1f)).toInt() - 1
            val colonnes = pad.toInt()..(pad + largeurVitesse).toInt()
            val encre = lignes.sumOf { y -> colonnes.count { x -> (image.getPixel(x, y) shr 16 and 0xFF) < 0x80 } }
            assertEquals("en $w × $h, la vitesse déborde sur $encre pixels sous sa case", 0, encre)
        }
    }

    /**
     * Le contrôle du CI : chaque configuration rend une image, et cette image montre la trace.
     *
     * Vérifier que le rendu ne lève pas d'exception ne suffirait pas — une carte entièrement
     * noire n'en lève aucune. On compte donc les pixels du ruban bleu : s'ils manquent, c'est
     * que le tracé n'est pas passé, et l'écran ne sert plus à rien.
     */
    @Test
    fun `chaque configuration rend un tableau de bord ou la trace se voit`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }

        for (portee in MapZoom.entries) {
            simulateur.portee = portee
            simulateur.zone = GuidanceZoneType.MAP
            var vues = 0
            for (part in PARTS_CONTROLEES) {
                val image = simulateur.image(simulateur.sortie.duree * part)
                assertEquals(Simulateur.LARGEUR, image.width)
                assertEquals(Simulateur.HAUTEUR, image.height)
                if (rubanVisible(image)) vues++
                if (part == PART_CAPTURE) {
                    ecrire(image, File(dossier, "carte-${portee.rangeMeters.toInt()}m.png"))
                }
            }
            assertTrue(
                "le ruban ne se voit qu'à $vues moments sur ${PARTS_CONTROLEES.size} " +
                    "à la portée ${portee.rangeMeters.toInt()} m",
                vues >= PARTS_CONTROLEES.size - 1,
            )
        }

        // Le profil en portrait, l'autre zone de guidage.
        simulateur.zone = GuidanceZoneType.PROFILE
        val profil = simulateur.image(simulateur.sortie.duree * PART_CAPTURE)
        assertTrue("le profil ne montre presque rien", couleursDistinctes(profil) > 12)
        ecrire(profil, File(dossier, "profil.png"))

        // Et le chemin de rejointe au rouge, quand le Karoo décroche de l'itinéraire.
        //
        // Le contrôle a été retourné le jour où le rouge a changé de porteur. Il exigeait que
        // le ruban bleu **disparaisse** — tout l'itinéraire passait alors au rouge. Or teindre
        // l'itinéraire, c'est teindre ce dont on ne s'est pas écarté, et cela laissait sans
        // réponse la seule question du moment : par où y retourner. Le bleu reste donc, et le
        // rouge dit le retour. Les deux doivent se voir ensemble.
        simulateur.zone = GuidanceZoneType.MAP
        simulateur.horsItineraire = true
        val decroche = simulateur.image(simulateur.sortie.duree * PART_CAPTURE)
        assertTrue("l'itinéraire a disparu alors qu'il reste à rejoindre", rubanVisible(decroche))
        assertTrue(
            "aucun chemin de rejointe en rouge",
            pixelsDe(decroche).count { it == FieldPalette.REJOIN } > 100,
        )
        ecrire(decroche, File(dossier, "hors-itineraire.png"))

        // Le drapeau d'arrivée, quand la fin du parcours entre dans la vue.
        simulateur.horsItineraire = false
        simulateur.portee = MapZoom.NEAR
        val approche = instantA(simulateur.sortie, PreviewData.route.totalDistance - APPROCHE_ARRIVEE_METRES)
        val arrivee = simulateur.image(approche.secondes)
        assertTrue("le ruban ne se voit pas à l'approche de l'arrivée", rubanVisible(arrivee))
        ecrire(arrivee, File(dossier, "carte-arrivee.png"))

        // Le bandeau se cadre sur la côte qu'on monte, en couleurs de pente, et revient à sa
        // portée une fois le sommet passé. Le col de la sortie fictive est pris à mi-pente,
        // puis un kilomètre après son sommet.
        val col = PreviewData.route.climbs.maxBy { it.totalElevation }
        val dansLeCol = simulateur.image(instantA(simulateur.sortie, col.startDistance + col.length / 2).secondes)
        assertTrue(
            "le bandeau ne montre pas les couleurs de pente dans le col",
            pixelsDeCouleurDePente(dansLeCol) > 500,
        )
        ecrire(dansLeCol, File(dossier, "carte-cote.png"))
        // Près du sommet, le dernier tronçon est plus court que cent mètres : sa case doit
        // quand même porter sa pente, écrite plus petit.
        ecrire(
            simulateur.image(instantA(simulateur.sortie, col.endDistance - 280.0).secondes),
            File(dossier, "carte-cote-sommet.png"),
        )

        val apresLeCol = simulateur.image(instantA(simulateur.sortie, col.endDistance + 1_000.0).secondes)
        assertEquals(
            "le bandeau garde les couleurs de pente après le sommet",
            0,
            pixelsDeCouleurDePente(apresLeCol),
        )
    }

    /** Les pixels du bandeau bas peints d'une couleur de pente ; le haut porte les zones de puissance. */
    private fun pixelsDeCouleurDePente(image: Bitmap): Int {
        val couleurs = ProfileRenderer.CLIMB_COLORS.toSet()
        val bandeau = image.height * 4 / 5
        val pixels = IntArray(image.width * (image.height - bandeau))
        image.getPixels(pixels, 0, image.width, 0, bandeau, image.width, image.height - bandeau)
        return pixels.count { it in couleurs }
    }

    /**
     * Le profil à venir, que la fenêtre montre à côté du tableau de bord.
     *
     * Il passe par les mêmes constructions de modèle et les mêmes rendus que l'appareil :
     * ce qu'on vérifie ici, c'est qu'il dessine réellement quelque chose à chaque moment de
     * la sortie. Un champ vide ne lève aucune exception et se compile parfaitement — et il
     * n'échouerait qu'à l'écran, où personne ne le regarderait avant une sortie.
     */
    @Test
    fun `le profil se dessine tout au long de la sortie`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }

        for (part in PARTS_CONTROLEES) {
            val secondes = simulateur.sortie.duree * part
            val profil = simulateur.imageProfil(secondes)
            assertEquals(Simulateur.LARGEUR, profil.width)
            assertEquals(Simulateur.HAUTEUR_PROFIL, profil.height)
            assertTrue(
                "le profil ne montre presque rien à ${(part * 100).toInt()} %",
                couleursDistinctes(profil) > 6,
            )

            if (part == PART_CAPTURE) {
                ecrire(profil, File(dossier, "champ-profil.png"))
            }
        }
    }

    /**
     * La marque de la carte suit le coureur, virages compris, malgré le retard du GPS.
     *
     * Le point rapporté a [RiderLocation.RETARD_CHAINE_MS] de retard. Prolongé en ligne
     * droite, il filait hors de la route dans les virages ; avancé le long du tracé, il doit
     * se tenir à quelques mètres du coureur tout au long de la sortie — et le profil, qui
     * prend la même abscisse, avec lui.
     */
    @Test
    fun `la marque rattrape le retard du GPS le long du trace`() {
        val sortie = SortieSimulee(PreviewData.route)
        val retard = RiderLocation.RETARD_CHAINE_MS / 1_000.0
        var pireBrut = 0.0
        var pireSuivi = 0.0
        var pireAbscisse = 0.0
        var secondes = retard
        while (secondes <= sortie.duree) {
            val vrai = sortie.a(secondes)
            val rapporte = sortie.a(secondes - retard)
            val suivie = RiderLocation(rapporte.position, rapporte.cap, receivedAtMillis = 1L)
                .suivie(PreviewData.route, rapporte.distance, nowMillis = 1L, speedMetersPerSecond = rapporte.vitesse)
            pireBrut = maxOf(pireBrut, Geo.distance(rapporte.position, vrai.position))
            pireSuivi = maxOf(pireSuivi, Geo.distance(suivie.point, vrai.position))
            pireAbscisse = maxOf(pireAbscisse, abs(suivie.distanceAlongRoute!! - vrai.distance))
            secondes += 1.0
        }
        assertTrue("le point brut devrait avoir du retard ($pireBrut m)", pireBrut > 15.0)
        assertTrue("la marque s'écarte de $pireSuivi m du coureur", pireSuivi < 8.0)
        assertTrue("le profil s'écarte de $pireAbscisse m du coureur", pireAbscisse < 8.0)
    }

    /** Le profil de montée se contrôle comme le reste, à chaque moment de la sortie. */
    @Test
    fun `le profil de montee se dessine tout au long de la sortie`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }
        // La première côte de l'itinéraire d'aperçu, à mi-pente : le bandeau y passe en Climber.
        val cote = PreviewData.route.climbs.minBy { it.startDistance }
        val dansLaCote = instantA(simulateur.sortie, cote.startDistance + cote.length / 2).secondes

        for (secondes in PARTS_CONTROLEES.map { simulateur.sortie.duree * it } + dansLaCote) {
            val montee = simulateur.imageMontee(secondes)
            assertTrue("le profil de montée est vide à $secondes s", couleursDistinctes(montee) > 6)
        }

        ecrire(simulateur.imageMontee(dansLaCote), File(dossier, "champ-montee.png"))
    }

    /** Le profil de montée scindé : ses deux moitiés se raccordent d'un champ à l'autre. */
    @Test
    fun `le profil de montee scinde se raccorde d'un champ a l'autre`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }
        val cote = PreviewData.route.climbs.minBy { it.startDistance }
        val dansLaCote = instantA(simulateur.sortie, cote.startDistance + cote.length / 2).secondes

        val (haut, bas) = simulateur.imageMonteeScindee(dansLaCote)
        assertEquals(Simulateur.HAUTEUR_PROFIL, haut.height)
        assertEquals(Simulateur.HAUTEUR_PROFIL, bas.height)
        // Chaque moitié doit porter une part de la courbe : une moitié vide trahirait un profil
        // tassé d'un seul côté de la couture.
        assertTrue("la moitié haute est vide", couleursDistinctes(haut) > 6)
        assertTrue("la moitié basse est vide", couleursDistinctes(bas) > 6)

        ecrire(simulateur.imageMonteeScindeeSurPage(dansLaCote), File(dossier, "champ-montee-scinde.png"))
        // Près de l'arrivée, la marque approche du bord droit : c'est là que la distance
        // parcourue passait sous les cartouches.
        val arrivee = instantA(simulateur.sortie, PreviewData.route.totalDistance - 150.0).secondes
        ecrire(simulateur.imageMonteeScindeeSurPage(arrivee), File(dossier, "champ-montee-scinde-arrivee.png"))
    }

    /** Planche provisoire : les remplissages proposés pour la part déjà parcourue, hors côte. */
    @Test
    fun `planche du remplissage de la part parcourue`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }
        val moments = listOf(0.25, 0.4, 0.5, 0.6, 0.75).associate { "$it" to simulateur.sortie.duree * it } +
            ("arrivee" to instantA(simulateur.sortie, PreviewData.route.totalDistance - 150.0).secondes)
        val retenu = ProfileRenderer.remplissageFait
        try {
            for (style in ProfileRenderer.RemplissageFait.entries) {
                ProfileRenderer.remplissageFait = style
                for ((nom, secondes) in moments) {
                    val base = "planche-fait-$nom-${style.name.lowercase()}"
                    ecrire(simulateur.imageMontee(secondes), File(dossier, "$base-seul.png"))
                    ecrire(simulateur.imageMonteeScindeeSurPage(secondes), File(dossier, "$base-scinde.png"))
                }
            }
        } finally {
            ProfileRenderer.remplissageFait = retenu
        }
    }

    /**
     * Le tableau de guidage, dans chacun de ses trois états.
     *
     * La carte et la côte se prennent sur la sortie fictive ; le carrefour sur une scène posée à la main,
     * parce que le décor engendré n'en produit pas à coup sûr. Les images partent dans `build/simulateur/guidage-*.png`, pour la planche.
     */
    @Test
    fun `le tableau de guidage montre chacun de ses etats`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }

        // Ce que la sortie fictive met au milieu de l'écran, toutes les vingt secondes.
        val etats = (0 until (simulateur.sortie.duree / 20).toInt()).map { i ->
            val secondes = i * 20.0
            secondes to simulateur.modeleGuidage(secondes).centre
        }
        println("tableau de guidage sur la sortie : " + etats.groupingBy { it.second::class.simpleName }.eachCount())

        // En cours de sortie et non au départ : la carte doit montrer du tracé déjà roulé.
        val cartes = etats.filter { it.second is CentreGuidage.Carte }
        val carte = cartes[cartes.size / 2].first
        ecrire(simulateur.imageGuidage(carte), File(dossier, "guidage-carte.png"))
        val cote = PreviewData.route.climbs.minBy { it.startDistance }
        val dansLaCote = instantA(simulateur.sortie, cote.startDistance + cote.length / 2).secondes
        val montee = simulateur.modeleGuidage(dansLaCote).centre
        assertTrue("à mi-côte, le milieu montre ${montee::class.simpleName}", montee is CentreGuidage.Montee || montee is CentreGuidage.Carrefour)
        ecrire(simulateur.imageGuidage(dansLaCote), File(dossier, "guidage-montee.png"))
        etats.firstOrNull { it.second is CentreGuidage.Carrefour }?.let {
            ecrire(simulateur.imageGuidage(it.first), File(dossier, "guidage-carrefour-sortie.png"))
        }

        // Un carrefour : on laisse une voie à droite, on prend la suivante.
        val carrefour = simulateur.imageScene(
            path = listOf(m(0.0, 0.0), m(0.0, 400.0), m(400.0, 400.0)),
            voies = listOf(
                voie(RoadKind.SECONDARY, 0.0 to -200.0, 0.0 to 900.0),
                voie(RoadKind.RESIDENTIAL, -250.0 to 150.0, 0.0 to 150.0),
                voie(RoadKind.RESIDENTIAL, 0.0 to 340.0, 300.0 to 340.0),
                voie(RoadKind.TERTIARY, -300.0 to 400.0, 0.0 to 400.0),
                voie(RoadKind.TERTIARY, 0.0 to 400.0, 400.0 to 400.0),
            ),
            along = 270.0,
            profil = ElevationProfile((0..80).map { ProfilePoint(it * 10.0, 120.0 + 18.0 * kotlin.math.sin(it / 9.0)) }),
            pente = 1.0,
            releve = simulateur.releveScene(vitesse = 7.0, puissance = 190.0, cardiaque = 138.0, pente = 1.0),
        )
        ecrire(carrefour, File(dossier, "guidage-carrefour.png"))
        ecrire(simulateur.imageGravel(carte), File(dossier, "gravel-carte.png"))
        ecrire(simulateur.imageGravel(dansLaCote), File(dossier, "gravel-cote.png"))
        for (sombre in listOf(false, true)) {
            val style = if (sombre) "sombre" else "clair"
            val plat = simulateur.imageEdge(carte, sombre)
            val cote = simulateur.imageEdge(dansLaCote, sombre)
            ecrire(plat, File(dossier, "edge-$style.png"))
            ecrire(cote, File(dossier, "edge-$style-cote.png"))
            assertTrue("le tableau Edge $style est vide", couleursDistinctes(plat) > 20)
            val compact = simulateur.imageCompact(carte, sombre)
            ecrire(compact, File(dossier, "compact-$style.png"))
            assertEquals(Simulateur.HAUTEUR_COMPACT, compact.height)
            assertTrue("Ride compact $style est vide", couleursDistinctes(compact) > 20)
        }
        // L'aperçu du sélecteur de champs remplit toutes les cases, et ses valeurs défilent.
        val apercu = simulateur.modelesEdgeApercu()
        for (modele in apercu) {
            val valeurs = listOf(modele.vitesse, modele.vitesseMoyenne, modele.puissanceMoyenne) +
                (listOf(modele.puissance, modele.coeur, modele.cadence) + modele.bas).map { it.valeur }
            assertTrue("une case de l'aperçu du Tableau Edge reste vide : $valeurs", "--" !in valeurs)
        }
        assertTrue("l'aperçu du Tableau Edge ne défile pas", apercu.map { it.vitesse }.toSet().size > 1)
        // Dans la côte, le bas de l'écran est le profil de montée ; hors côte, les six cases.
        assertTrue("le Tableau Edge n'a pas de profil dans la côte", simulateur.modeleEdge(dansLaCote).profilCote != null)
        assertTrue("le Tableau Edge montre un profil hors côte", simulateur.modeleEdge(carte).profilCote == null)
        // Seul le ClimbPro du Karoo fait basculer l'écran : une côte de l'itinéraire qu'il
        // n'annonce pas laisse les six cases en place.
        assertTrue(
            "le Tableau Edge bascule sur une côte que le Karoo n'annonce pas",
            simulateur.modeleEdge(dansLaCote, sansClimbPro = true).profilCote == null,
        )
        // Le Karoo publie un D+ restant nul sur certains itinéraires : à mi-côte, le profil
        // monte encore, et c'est lui que la case doit donner.
        val deniveleMuet = simulateur.modeleEdge(dansLaCote, deniveleDuKaroo = 0.0).bas[1].valeur
        assertTrue(
            "le Tableau Edge recopie le D+ restant nul du Karoo à mi-côte : $deniveleMuet",
            deniveleMuet != "0" && deniveleMuet != "--",
        )
        // La case du virage, qui lisait le fond de carte, est redevenue la température.
        val temperature = simulateur.modeleEdge(carte).bas[4]
        assertTrue("le Tableau Edge n'affiche pas la température : ${temperature.valeur}", temperature.valeur != "--")
        // La case de la pente porte le rapport engagé, en chiffres ; dans une côte, le profil
        // qui remplace les cases le reprend dans son coin.
        val rapport = simulateur.modeleEdge(carte).bas[2]
        assertTrue("le Tableau Edge n'affiche pas le rapport : ${rapport.valeur}", rapport.valeur != "--")
        assertTrue(
            "le profil de côte du Tableau Edge ne porte pas le rapport",
            simulateur.modeleEdge(dansLaCote).profilCote?.rapport != null,
        )
        assertTrue("le tableau gravel est vide", couleursDistinctes(simulateur.imageGravel(carte)) > 20)

        assertTrue("la scène du carrefour est vide", couleursDistinctes(carrefour) > 6)
    }

    private val origineScene = GeoPoint(45.18, 5.72)

    /** Un point de scène, en mètres est et nord depuis l'origine. */
    private fun m(est: Double, nord: Double): GeoPoint =
        Geo.advance(Geo.advance(origineScene, 90.0, est), 0.0, nord)

    private fun voie(kind: RoadKind, vararg points: Pair<Double, Double>) = RoadSegment(
        kind = kind,
        surface = RoadSurface.PAVED,
        latitudes = points.map { (m(it.first, it.second).lat * 1e6).toInt() }.toIntArray(),
        longitudes = points.map { (m(it.first, it.second).lng * 1e6).toInt() }.toIntArray(),
    )

    /**
     * Les cases de bilan, à la taille qu'elles ont sur une page qui en porte six.
     *
     * Elles se contrôlent aux mêmes moments que le reste, et pour la même raison : une case
     * qui n'a rien à dire ne lève aucune exception et se compile parfaitement. Elle ne se
     * verrait qu'à l'écran, en roulant, c'est-à-dire trop tard.
     */
    @Test
    fun `les cases de bilan se dessinent tout au long de la sortie`() {
        val simulateur = Simulateur(context)
        val dossier = File("build/simulateur").apply { mkdirs() }

        for (part in PARTS_CONTROLEES) {
            val secondes = simulateur.sortie.duree * part
            for (variante in Bilan.entries) {
                val image = simulateur.imageBilan(variante, secondes)
                assertEquals(Simulateur.LARGEUR_BILAN, image.width)
                assertEquals(Simulateur.HAUTEUR_BILAN, image.height)
                assertTrue(
                    "la case $variante ne montre presque rien à ${(part * 100).toInt()} %",
                    couleursDistinctes(image) > 2,
                )
            }
            if (part == PART_CAPTURE) ecrirePagesDeBilan(simulateur, secondes, dossier, "champ-bilan")
        }

        // Une seconde planche à la fin de la sortie. Trois cases n'existent pas au quart :
        // la dérive se tait sous une heure d'effort, les arrêts n'ont pas encore eu lieu, et
        // la batterie n'a pas assez descendu pour qu'on lui connaisse une pente. Une planche
        // qui ne montre que leurs messages d'attente ne les juge pas.
        val fin = simulateur.sortie.duree * PART_CAPTURE_FIN
        ecrirePagesDeBilan(simulateur, fin, dossier, "champ-bilan-fin")
    }

    /** Une image par page : « champ-bilan.png » pour la première, « champ-bilan-2.png »… */
    private fun ecrirePagesDeBilan(simulateur: Simulateur, secondes: Double, dossier: File, nom: String) {
        Simulateur.PAGES_BILAN.forEachIndexed { rang, cases ->
            val suffixe = if (rang == 0) "" else "-${rang + 1}"
            ecrire(pageDeBilan(simulateur, secondes, cases), File(dossier, "$nom$suffixe.png"))
        }
    }

    /**
     * Une page de cases de bilan, posée comme sur le Karoo : deux colonnes, trois rangs.
     * Une page incomplète garde sa hauteur, ses rangs vides compris.
     *
     * Elles se jugent ensemble et non une par une — c'est tout leur propos, une page où l'on
     * lit le bilan d'un coup d'œil — et six fichiers séparés ne montreraient pas si leurs
     * chiffres s'alignent, si leurs libellés font famille, si un aplat écrase ses voisins.
     * Les traits sont ceux que le Karoo pose lui-même entre les champs d'une page.
     */
    private fun pageDeBilan(simulateur: Simulateur, secondes: Double, cases: List<Bilan>): Bitmap {
        val largeur = Simulateur.LARGEUR_BILAN
        val hauteur = Simulateur.HAUTEUR_BILAN
        val rangs = (cases.size + 1) / 2
        val page = Bitmap.createBitmap(largeur * 2, hauteur * rangs, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(page)
        cases.forEachIndexed { index, variante ->
            val x = (index % 2) * largeur
            val y = (index / 2) * hauteur
            canvas.drawBitmap(simulateur.imageBilan(variante, secondes), x.toFloat(), y.toFloat(), null)
        }
        val trait = Paint().apply { color = SEPARATEUR }
        for (rang in 1 until rangs) {
            canvas.drawRect(0f, (rang * hauteur).toFloat(), page.width.toFloat(), (rang * hauteur + 1).toFloat(), trait)
        }
        canvas.drawRect(largeur.toFloat(), 0f, (largeur + 1).toFloat(), page.height.toFloat(), trait)
        return page
    }

    /* -------------------------------------------------------------- la fenêtre */

    /**
     * Joue la sortie dans une fenêtre, jusqu'à ce qu'on la ferme.
     *
     * Ce n'est pas un test : c'est l'application, logée dans un test parce que le moteur
     * graphique d'Android n'est disponible sur une machine de bureau que sous Robolectric.
     * Elle ne s'ouvre donc que sur demande expresse — `./gradlew :app:simulateur` — et reste
     * ignorée partout ailleurs, CI compris.
     */
    @Test
    fun `la fenetre joue la sortie`() {
        Assume.assumeTrue(
            "fenêtre demandée seulement par ./gradlew :app:simulateur",
            System.getProperty(PROPRIETE_FENETRE) != null,
        )

        preparerLAffichage()

        val simulateur = Simulateur(context)
        val fenetre = FenetreSimulateur(
            largeurChamp = Simulateur.LARGEUR,
            hauteurChamp = Simulateur.HAUTEUR,
        )
        var secondes = 0.0
        var acceleration = 16.0
        var enPause = false

        while (fenetre.estOuverte) {
            while (true) {
                val commande = fenetre.prochaineCommande() ?: break
                when (commande) {
                    Commande.PAUSE -> enPause = !enPause
                    Commande.RECULER -> secondes = (secondes - 10 * acceleration).coerceAtLeast(0.0)
                    Commande.AVANCER -> secondes = avancer(secondes, 10 * acceleration, simulateur)
                    Commande.PLUS_VITE -> acceleration = (acceleration * 2).coerceAtMost(64.0)
                    Commande.MOINS_VITE -> acceleration = (acceleration / 2).coerceAtLeast(0.5)
                    Commande.PORTEE -> simulateur.portee = simulateur.portee.next()
                    Commande.ZONE -> simulateur.zone = when (simulateur.zone) {
                        GuidanceZoneType.MAP -> GuidanceZoneType.PROFILE
                        GuidanceZoneType.PROFILE -> GuidanceZoneType.MAP
                    }
                    Commande.HORS_ITINERAIRE ->
                        simulateur.horsItineraire = !simulateur.horsItineraire
                    Commande.RECOMMENCER -> secondes = 0.0
                    // Pas fins : la fenêtre s'ouvre à la taille physique de l'appareil, et
                    // ces touches servent à la corriger à la règle, non à confortablement zoomer.
                    Commande.AGRANDIR -> fenetre.agrandir(1.05)
                    Commande.REDUIRE -> fenetre.agrandir(1 / 1.05)
                }
            }

            if (!enPause) {
                secondes = avancer(secondes, acceleration / IMAGES_PAR_SECONDE, simulateur)
            }
            fenetre.montrer(
                champs(simulateur, secondes),
                ligneEtat(simulateur, secondes, acceleration, enPause),
            )
            Thread.sleep((1_000 / IMAGES_PAR_SECONDE).toLong())
        }
    }

    /* -------------------------------------------------------------- outillage */

    /**
     * Tous les champs graphiques de l'extension, au même instant de la sortie.
     *
     * Le champ « Prochain point d'intérêt » n'y est pas : il est numérique, le Karoo le dessine
     * lui-même à partir d'une valeur, et l'extension n'en produit aucune image à montrer.
     */
    private fun champs(simulateur: Simulateur, secondes: Double): List<Champ> = listOf(
        // Les pleines pages d'abord, chacune tenant sa colonne ; les champs de bande ensuite.
        champ("Tableau de bord", simulateur.image(secondes)),
        champ("Tableau de guidage", simulateur.imageGuidage(secondes)),
        champ("Tableau gravel", simulateur.imageGravel(secondes)),
        champ("Tableau Edge clair", simulateur.imageEdge(secondes, sombre = false)),
        champ("Tableau Edge sombre", simulateur.imageEdge(secondes, sombre = true)),
        champ("Ride compact", simulateur.imageCompact(secondes, sombre = true)),
        champ("Profil à venir", simulateur.imageProfil(secondes)),
        champ("Bilan 1/2", pageDeBilan(simulateur, secondes, Simulateur.PAGES_BILAN[0])),
        champ("Bilan 2/2", pageDeBilan(simulateur, secondes, Simulateur.PAGES_BILAN[1])),
        champ("Profil de montée", simulateur.imageMontee(secondes)),
        champ("Profil de montée (haut + bas)", simulateur.imageMonteeScindeeSurPage(secondes)),
    )

    private fun champ(nom: String, image: Bitmap) =
        Champ(nom, pixelsDe(image), image.width, image.height)

    private fun avancer(secondes: Double, pas: Double, simulateur: Simulateur): Double =
        (secondes + pas).coerceIn(0.0, simulateur.sortie.duree)

    private fun ligneEtat(
        simulateur: Simulateur,
        secondes: Double,
        acceleration: Double,
        enPause: Boolean,
    ): String {
        val instant = simulateur.sortie.a(secondes)
        return String.format(
            Locale.FRANCE,
            "%02d:%02d  %5.2f km  %5.1f km/h  %+5.1f %%  %3.0f bpm  %3.0f tr/min  " +
                "portée %4d m  ×%s%s",
            (secondes / 60).toInt(),
            (secondes % 60).toInt(),
            instant.distance / 1_000,
            instant.vitesse * 3.6,
            instant.pente,
            instant.cardiaque,
            instant.cadence,
            simulateur.portee.rangeMeters.toInt(),
            if (acceleration >= 1) acceleration.toInt().toString() else "½",
            if (enPause) "  [pause]" else "",
        )
    }

    /**
     * Le ruban bleu se voit-il ?
     *
     * On ne cherche pas la teinte exacte : elle est composée sur le fond, et l'antialiasing
     * la nuance sur ses bords. Un bleu franc suffit à distinguer le tracé du décor, dont
     * l'eau et les ruisseaux n'ont qu'un bleu pâle ou grisé, sous le seuil.
     */
    private fun rubanVisible(image: Bitmap): Boolean {
        var bleus = 0
        for (pixel in pixelsDe(image)) {
            val rouge = (pixel shr 16) and 0xFF
            val vert = (pixel shr 8) and 0xFF
            val bleu = pixel and 0xFF
            if (bleu > 170 && bleu - rouge > 60 && bleu - vert > 40) bleus++
        }
        return bleus > 300
    }

    private fun couleursDistinctes(image: Bitmap): Int = pixelsDe(image).toHashSet().size

    /** Les pixels ARGB de l'image, rangés par lignes. */
    private fun pixelsDe(image: Bitmap): IntArray {
        val pixels = IntArray(image.width * image.height)
        image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
        return pixels
    }

    /**
     * Écrit une image de contrôle.
     *
     * L'encodage passe par Android lui-même et non par ImageIO : « javax.imageio » n'existe
     * pas plus que « java.awt » dans un test unitaire d'Android.
     */
    private fun ecrire(image: Bitmap, fichier: File) {
        FileOutputStream(fichier).use { sortie ->
            surFond(image).compress(Bitmap.CompressFormat.PNG, 100, sortie)
        }
    }

    /**
     * Repose le fond de l'appareil derrière une image de champ.
     *
     * Les champs arrivent **transparents** : le rendu ne peint rien derrière lui, parce que
     * c'est le Karoo qui pose le fond et que le champ vient s'y déposer. Une image écrite
     * telle quelle se retrouve sur le blanc du lecteur — celui du README de GitHub, par
     * exemple — où le texte clair et les traits pâles disparaissent.
     *
     * L'aplati n'est fait qu'au moment d'écrire le fichier : les contrôles, eux, travaillent
     * sur l'image transparente, celle que le champ produit réellement. Compter les pixels du
     * ruban sur une image déjà fondue dans un fond compterait aussi le fond.
     */
    private fun surFond(image: Bitmap): Bitmap {
        val opaque = Bitmap.createBitmap(image.width, image.height, Bitmap.Config.ARGB_8888)
        Canvas(opaque).apply {
            drawColor(FOND)
            drawBitmap(image, 0f, 0f, null)
        }
        return opaque
    }

    /** L'instant où le coureur passe à une distance donnée du départ. */
    private fun instantA(sortie: SortieSimulee, metres: Double): InstantSortie {
        var bas = 0.0
        var haut = sortie.duree
        repeat(40) {
            val milieu = (bas + haut) / 2
            if (sortie.a(milieu).distance < metres) bas = milieu else haut = milieu
        }
        val instant = sortie.a((bas + haut) / 2)
        check(abs(instant.distance - metres) < 50) {
            "le coureur ne passe pas à $metres m (trouvé ${instant.distance} m)"
        }
        return instant
    }

    private companion object {
        /** Moments de la sortie où le rendu est contrôlé, en part de sa durée. */
        val PARTS_CONTROLEES = listOf(0.05, 0.25, 0.5, 0.75, 0.95)

        /**
         * Le moment de la sortie que les captures montrent.
         *
         * Pas le premier contrôle : à cinq pour cent, l'allure n'est pas encore apprise —
         * il faut trois minutes de roulage et deux de montée — et le budget d'effort n'a
         * rien à dire. Les images du README montraient donc « Allure en cours
         * d'apprentissage », ce qui est exact et sans intérêt pour illustrer un champ.
         *
         * À un quart de la sortie, la première côte est passée : les quatre postes du budget
         * existent, l'heure d'arrivée porte sa marge, un point d'eau est devant, et le
         * couloir de virages en contient. Tous les champs ont quelque chose à montrer.
         */
        const val PART_CAPTURE = 0.25

        /**
         * Le second moment que les cases de bilan montrent : la fin de la sortie.
         *
         * Un bilan n'existe pas au départ. Trois des dix cases demandent du temps avant de
         * dire quoi que ce soit — une heure d'effort pour la dérive, une halte pour les
         * arrêts, quelques points de charge pour la batterie — et c'est précisément ce qui
         * fait leur intérêt. Les juger au quart de la sortie reviendrait à juger un compteur
         * kilométrique sur le parking.
         */
        const val PART_CAPTURE_FIN = 0.98

        /** Ce qu'il reste à faire sur la capture d'arrivée : le drapeau tient dans la vue à 300 m. */
        const val APPROCHE_ARRIVEE_METRES = 180.0

        /**
         * Le fond que l'appareil pose derrière un champ.
         *
         * La même valeur que celle de la fenêtre du simulateur (`FenetreSimulateur`), et pour
         * la même raison : c'est ce que le coureur a derrière les yeux. Elle est recopiée
         * plutôt que partagée, le module `sim/` ne pouvant pas être lu depuis un test unitaire
         * d'Android — il parle `java.awt`, absent d'`android.jar`.
         */
        const val FOND = 0xFF202224.toInt()

        /** Le trait que le Karoo pose entre deux champs d'une même page. */
        const val SEPARATEUR = 0xFF3A3F44.toInt()

        const val IMAGES_PAR_SECONDE = 10
        const val PROPRIETE_FENETRE = "guidage.simulateur"
    }
}
