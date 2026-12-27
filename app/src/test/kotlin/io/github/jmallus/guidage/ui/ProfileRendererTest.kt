package io.github.jmallus.guidage.ui

import android.graphics.Bitmap
import android.graphics.Color
import io.github.jmallus.guidage.core.ElevationProfile
import io.github.jmallus.guidage.core.FisheyeScale
import io.github.jmallus.guidage.core.Guidance
import io.github.jmallus.guidage.core.ProfilePoint
import io.github.jmallus.guidage.core.ProfileWindow
import io.github.jmallus.guidage.core.Route
import io.github.jmallus.guidage.core.RouteClimb
import io.github.jmallus.guidage.core.RoutePoi
import io.github.jmallus.guidage.extension.MoitieProfil
import io.github.jmallus.guidage.extension.ProfilScinde
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Ce que le profil œil de poisson doit montrer, vérifié sur les pixels qu'il produit.
 *
 * L'échelle comprimée se prête mal à la relecture de code : une erreur de sens dans la
 * projection, une colonne oubliée ou un relief lointain avalé se compilent tous parfaitement
 * et ne se voient que sur l'image. Les contrôles portent donc sur les deux promesses de la
 * vue — le premier plan est franc, et le lointain n'a pas disparu — et sur ce que la
 * compression ne doit pas coûter : une silhouette continue et des graduations irrégulières.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "night")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfileRendererTest {

    private val palette get() = FieldPalette.of(RuntimeEnvironment.getApplication())

    /**
     * Un parcours de quarante kilomètres avec une rampe courte tout de suite et un col loin.
     *
     * Les deux échelles doivent être dans la donnée, sans quoi la projection n'a rien à
     * démontrer : c'est précisément leur cohabitation qui rendait le réglage de portée
     * impossible à régler.
     */
    private val route = Route(
        name = "Rampe et col",
        totalDistance = 40_000.0,
        profile = ElevationProfile(
            buildList {
                add(ProfilePoint(0.0, 100.0))
                add(ProfilePoint(300.0, 130.0))   // rampe courte, 10 %
                add(ProfilePoint(900.0, 120.0))
                add(ProfilePoint(20_000.0, 200.0))
                add(ProfilePoint(30_000.0, 900.0)) // le col
                add(ProfilePoint(40_000.0, 250.0))
            },
        ),
    )

    private fun image(largeur: Int = 320, hauteur: Int = 140): Bitmap = ProfileRenderer.render(
        largeur,
        hauteur,
        ProfileFieldModel(
            window = Guidance.profileToFinish(route, 0.0),
            rangeLabel = "40,0 km",
            ascentLabel = "+780 m",
        ),
        palette,
    )

    /**
     * Les teintes de la silhouette : l'aplat voilé et la crête franche, au jaune du Karoo.
     *
     * Les relever sert à ne lire que la silhouette. Un test qui prendrait tout pixel non
     * transparent lirait aussi les libellés du haut et les graduations du bas — et le premier
     * écrit du texte plus haut que le col ne montera jamais, de sorte qu'un contrôle sur le
     * point culminant passerait en désignant une lettre.
     *
     * Elles se reconnaissent à leur teinte, non à leur valeur exacte : l'aplat est voilé, et un
     * pixel translucide posé sur un fond vide ne rend pas ses composantes au pixel près une
     * fois relu ; la crête est adoucie, et sur une pente son cœur même est un mélange. Rien
     * d'autre sur la bande n'est jaune — les libellés sont bleus ou blancs, les jalons magenta.
     */
    private fun estJaune(pixel: Int): Boolean =
        Color.alpha(pixel) > 0x40 && Color.red(pixel) > 0xB0 && Color.green(pixel) > 0x90 && Color.blue(pixel) < 0x60

    /** Hauteur du sommet de la silhouette dans chaque colonne, ou la hauteur si elle est vide. */
    private fun crete(image: Bitmap): List<Int> =
        (0 until image.width).map { x ->
            (0 until image.height).firstOrNull { y -> estJaune(image.getPixel(x, y)) } ?: image.height
        }

    @Test
    fun `sous les cases le profil prend leurs troncons de cent metres`() {
        // Une côte de 3 km : 2 km à 4 %, puis 1 km à 9 %.
        val profil = listOf(ProfilePoint(0.0, 0.0), ProfilePoint(2_000.0, 80.0), ProfilePoint(3_000.0, 170.0))
        val cote = RouteClimb(0.0, 3_000.0, 5.7, 170.0)
        val troncons = ProfileRenderer.tronconsDuProfil(cote, profil, 500.0, 1_800.0..2_400.0)

        // Les cases couvrent 1 800 à 2 400 : la même découpe et les mêmes pentes qu'elles.
        val detailles = troncons.filter { it.debut >= 1_800.0 && it.fin <= 2_400.0 }
        assertEquals(6, detailles.size)
        assertEquals(4.0, detailles.first().pente, 0.01)
        assertEquals(9.0, detailles.last().pente, 0.01)
        // Ailleurs, les tronçons longs, et rien ne manque ni ne se recouvre.
        assertEquals(0.0, troncons.first().debut, 0.0)
        assertEquals(3_000.0, troncons.last().fin, 0.0)
        troncons.zipWithNext { a, b -> assertEquals(a.fin, b.debut, 0.001) }
    }

    @Test
    fun `une cote se decoupe par cent metres depuis son pied`() {
        val profil = listOf(ProfilePoint(0.0, 100.0), ProfilePoint(10_000.0, 700.0))
        val col = ProfileRenderer.troncons(RouteClimb(1_000.0, 6_530.0, 6.0, 390.0), profil)

        assertEquals(65, col.size)
        assertEquals(1_100.0, col.first().fin, 1e-6)
        assertEquals(6.0, col.first().pente, 1e-6)
        // Les trente mètres de reste rejoignent le dernier tronçon.
        assertEquals(7_530.0, col.last().fin, 1e-6)
        assertEquals(130.0, col.last().fin - col.last().debut, 1e-6)
    }

    @Test
    fun `au pas d un demi seuls les entiers s ecrivent`() {
        // Le relevé d'une sortie : à 1,4 km de l'arrivée, l'axe lisait « 37 38 38 39 39 40 40 ».
        val graduations = ProfileRenderer.absoluteLabels(36.9, 40.2, 0.5)

        assertEquals(listOf(37.0, 37.5, 38.0, 38.5, 39.0, 39.5, 40.0), graduations.map { it.first })
        assertEquals(listOf("37", "", "38", "", "39", "", "40"), graduations.map { it.second })
    }

    @Test
    fun `une fenetre sans deux entiers ecrit ses demis`() {
        val graduations = ProfileRenderer.absoluteLabels(39.2, 40.3, 0.5)

        assertEquals(listOf(39.5, 40.0), graduations.map { it.first })
        assertTrue("les demis doivent porter leur décimale : $graduations", graduations.all { it.second.length >= 3 })
    }

    /** La promesse : le col de la fin n'est pas avalé par la compression. */
    @Test
    fun `le col lointain reste le point haut de la bande`() {
        val image = image()
        val sommets = crete(image)
        // Le trait de position se tient au bord gauche, du même jaune que la crête, et monte
        // jusqu'en haut de la bande : il ferait un faux sommet. On cherche au-delà de lui.
        val plusHaut = sommets.withIndex()
            .filter { it.index > image.width / 10 && it.value < image.height }
            .minByOrNull { it.value }
        assertTrue("aucune silhouette dessinée", plusHaut != null)

        val attendu = FisheyeScale(40_000.0).fractionAt(30_000.0) * image.width
        assertTrue(
            "le sommet est en ${plusHaut!!.index}, attendu vers $attendu",
            abs(plusHaut.index - attendu) < image.width * 0.08,
        )
    }

    /**
     * La silhouette est d'un seul jaune, celui de l'itinéraire du Karoo : aucune teinte de
     * pente ne s'y glisse plus.
     */
    @Test
    fun `la bande ne porte aucune teinte de pente`() {
        val image = image()
        val pentes = (-25..25).map { FieldPalette.gradeColor(it.toDouble()) }.filterNot(::estJaune).toSet()
        val intruses = buildSet {
            for (x in 0 until image.width) {
                for (y in 0 until image.height) {
                    val pixel = image.getPixel(x, y)
                    if (pixel in pentes) add(pixel)
                }
            }
        }
        assertTrue("teintes de pente trouvées : $intruses", intruses.isEmpty())
        val jaune = crete(image).count { it < image.height }
        assertTrue("la silhouette jaune manque : $jaune colonnes", jaune > image.width / 2)
    }

    /**
     * Aucune colonne vide sous la silhouette.
     *
     * Le rendu dessinait autrefois un rectangle par segment du relevé ; là où l'échelle
     * comprime, cent segments tombaient dans la même colonne et les colonnes voisines
     * restaient vides — le profil lointain se criblait de trous. Passer aux colonnes a
     * précisément corrigé cela, et rien d'autre ne le vérifierait.
     */
    @Test
    fun `la silhouette est continue sur toute la largeur`() {
        val image = image()
        val sommets = crete(image)
        // Les marges gauche et droite ne portent rien : le contrôle porte sur ce qui est
        // entre la première et la dernière colonne peintes, où aucun trou n'est admis.
        val premiere = sommets.indexOfFirst { it < image.height }
        val derniere = sommets.indexOfLast { it < image.height }
        assertTrue("rien n'est dessiné", premiere >= 0 && derniere - premiere > image.width / 2)

        val vides = (premiere..derniere).count { sommets[it] >= image.height }
        assertTrue("$vides colonnes sans relief entre $premiere et $derniere", vides == 0)
    }

    /** Un champ très court perd les chiffres de l'axe, mais jamais le dessin. */
    @Test
    fun `un champ court se dessine encore`() {
        val image = image(largeur = 200, hauteur = 48)
        val peintes = crete(image).count { it < image.height }
        assertTrue("seulement $peintes colonnes peintes", peintes > image.width / 2)
    }

    /**
     * Un point d'intérêt pose un jalon, et à sa distance.
     *
     * Le contrôle porte sur la teinte exacte : la marque est pleine et opaque, donc son
     * cœur porte le magenta sans mélange. Vérifier seulement qu'« il y a des pixels » ne
     * dirait pas si le jalon est au bon endroit — et l'échelle comprimée est précisément ce
     * qui rend ce placement facile à manquer.
     */
    @Test
    fun `un point d'interet pose un jalon a sa distance`() {
        val image = ProfileRenderer.render(
            320,
            140,
            ProfileFieldModel(
                window = Guidance.profileToFinish(route, 0.0),
                pois = listOf(RoutePoi("eau", "Fontaine", "water", 12_000.0)),
            ),
            palette,
        )
        val colonnes = (0 until image.width).filter { x ->
            (0 until image.height).any { y -> image.getPixel(x, y) == FieldPalette.POI }
        }
        assertTrue("aucun jalon dessiné", colonnes.isNotEmpty())

        val attendu = FisheyeScale(40_000.0).fractionAt(12_000.0) * image.width
        assertTrue(
            "jalon en $colonnes, attendu vers $attendu",
            colonnes.any { abs(it - attendu) < image.width * 0.10 },
        )
    }

    /** Et sans point d'intérêt, aucun pixel de cette teinte : le jalon ne s'invente pas. */
    @Test
    fun `sans point d'interet aucun jalon`() {
        val image = image()
        val magenta = (0 until image.width).sumOf { x ->
            (0 until image.height).count { y -> image.getPixel(x, y) == FieldPalette.POI }
        }
        assertTrue("$magenta pixels de jalon alors qu'aucun point n'est fourni", magenta == 0)
    }

    /**
     * Deux points d'intérêt voisins dans le lointain ne donnent qu'un jalon.
     *
     * Là où l'échelle comprime, plusieurs points tombent dans la même colonne : les dessiner
     * tous produirait une tache dont on ne saurait ni combien ils sont, ni où.
     */
    @Test
    fun `deux points confondus au loin ne donnent qu'un jalon`() {
        fun jalons(pois: List<RoutePoi>): Int {
            val image = ProfileRenderer.render(
                320,
                140,
                ProfileFieldModel(window = Guidance.profileToFinish(route, 0.0), pois = pois),
                palette,
            )
            // Un jalon est une plage continue de colonnes portant la teinte ; on compte les
            // plages, et non les colonnes, pour ne pas confondre largeur et nombre.
            val portantes = (0 until image.width).map { x ->
                (0 until image.height).any { y -> image.getPixel(x, y) == FieldPalette.POI }
            }
            return portantes.filterIndexed { i, ici -> ici && (i == 0 || !portantes[i - 1]) }.size
        }

        val loin = listOf(
            RoutePoi("a", null, "water", 39_000.0),
            RoutePoi("b", null, "water", 39_050.0),
        )
        assertTrue("les deux points lointains devraient se fondre", jalons(loin) == 1)

        val separes = listOf(
            RoutePoi("a", null, "water", 1_000.0),
            RoutePoi("b", null, "water", 12_000.0),
        )
        assertTrue("deux points bien séparés doivent rester deux", jalons(separes) == 2)
    }

    /**
     * Deux ravitaillements proches mais distincts restent deux.
     *
     * C'est le défaut qui a mordu en grossissant la marque : l'écart de fusion était indexé
     * sur sa demi-largeur, si bien que la grossir a porté le seuil à vingt-six pixels et
     * effacé le second de deux points séparés de 1,4 km — donc de seize pixels, parfaitement
     * distincts.
     *
     * Le contrôle ne compte pas les plages contiguës : à cette taille les deux marques se
     * touchent et n'en formeraient qu'une seule. Il regarde **jusqu'où va la teinte** : un
     * jalon posé au premier point ne peut pas atteindre l'abscisse du second, si bien qu'une
     * couleur trouvée là prouve qu'il y en a bien deux.
     */
    @Test
    fun `deux ravitaillements proches restent deux`() {
        val image = ProfileRenderer.render(
            320,
            140,
            ProfileFieldModel(
                window = Guidance.profileToFinish(route, 0.0),
                pois = listOf(
                    RoutePoi("a", null, "water", 4_200.0),
                    RoutePoi("b", null, "convenience_store", 5_600.0),
                ),
            ),
            palette,
        )
        val derniere = (0 until image.width).lastOrNull { x ->
            (0 until image.height).any { y -> image.getPixel(x, y) == FieldPalette.POI }
        }
        assertTrue("aucun jalon dessiné", derniere != null)

        val second = FisheyeScale(40_000.0).fractionAt(5_600.0) * image.width
        assertTrue(
            "la teinte s'arrête en $derniere ; le second jalon, vers $second, manque",
            derniere!! >= second - 2,
        )
    }

    /**
     * Sur le profil scindé, un plat posé à la couture reste visible.
     *
     * Relevé en sortie : la crête disparaissait sur plusieurs centaines de mètres en passant
     * d'un champ à l'autre, parce que la bande jetée entre les deux était plus haute qu'elle.
     */
    @Test
    fun `une crete a la couture du profil scinde ne disparait pas`() {
        val hauteur = 160
        val x = 100
        var altitude = 30.0
        while (altitude <= 50.0) {
            val plat = listOf(ProfilePoint(0.0, altitude), ProfilePoint(1_000.0, altitude))
            val modele = ProfileFieldModel(
                window = ProfileWindow(plat, 0.0, 1_000.0, 0.0, 80.0),
                // Tout est derrière le coureur : la crête blanche, la plus fine.
                positionDistance = 1_000.0,
                compressed = false,
                rapport = "40×16",
            )
            fun moitie(m: MoitieProfil): Bitmap {
                val cadre = ProfilScinde.cadre(m, hauteur, rangs = 15, rangsAutre = 15)
                val entier = ProfileRenderer.render(478, cadre.hauteurTotale, modele, palette)
                return Bitmap.createBitmap(entier, 0, cadre.decalage, 478, hauteur)
            }
            // Du blanc, et non toute encre : les hachures jaunes sous la crête passeraient pour elle.
            fun encre(image: Bitmap, lignes: IntRange) = lignes.any {
                val pixel = image.getPixel(x, it)
                Color.alpha(pixel) > 0x80 && Color.blue(pixel) > 0x80
            }
            // Ni l'en-tête ni l'axe : le seul blanc de cette colonne est la crête.
            val visible = encre(moitie(MoitieProfil.HAUT), 60 until hauteur) ||
                encre(moitie(MoitieProfil.BAS), 0 until hauteur - 60)
            assertTrue("la crête à $altitude m tombe dans la couture", visible)
            altitude += 0.2
        }
    }

    /** Hors côte, ce qui est parcouru se hachure ; ce qui vient reste un aplat plein. */
    @Test
    fun `la part parcourue est hachuree et la suite pleine`() {
        val plat = listOf(ProfilePoint(0.0, 60.0), ProfilePoint(1_000.0, 60.0))
        val image = ProfileRenderer.render(
            478,
            160,
            ProfileFieldModel(
                window = ProfileWindow(plat, 0.0, 1_000.0, 0.0, 80.0),
                positionDistance = 500.0,
                compressed = false,
            ),
            palette,
        )
        // Une ligne à mi-hauteur, sous la crête et au-dessus de l'axe, loin de la marque.
        fun peints(colonnes: IntRange) =
            colonnes.count { Color.alpha(image.getPixel(it, 90)) > 0x40 } / colonnes.count().toDouble()
        val derriere = peints(40..200)
        assertTrue("la part parcourue n'est pas hachurée ($derriere)", derriere in 0.2..0.8)
        assertEquals("la suite n'est pas pleine", 1.0, peints(280..440), 0.0)
    }

    /**
     * La distance parcourue ne passe pas sous la puissance, le cœur et le rapport.
     *
     * Relevé en sortie : à l'approche de l'arrivée, la marque glisse vers la droite et son
     * étiquette disparaissait sous les cartouches. Sa boîte claire doit garder toute sa
     * largeur, où que soit le coureur.
     */
    @Test
    fun `la distance parcourue reste entiere a cote des cartouches`() {
        val plat = listOf(ProfilePoint(0.0, 40.0), ProfilePoint(1_000.0, 40.0))
        fun largeurEtiquette(part: Double): Int {
            val image = ProfileRenderer.render(
                478,
                324,
                ProfileFieldModel(
                    window = ProfileWindow(plat, 0.0, 1_000.0, 0.0, 80.0),
                    positionDistance = part * 1_000.0,
                    positionLabel = "162,5",
                    compressed = false,
                    rapport = "40×21",
                    mesures = listOf(Mesure("1050", 0xFF2E7D5B.toInt()), Mesure("154", 0xFFD9737A.toInt())),
                ),
                palette,
            )
            // Une ligne au-dessus des chiffres, dans la boîte : l'aplat y est continu.
            return (0 until image.width).count { image.getPixel(it, 12) == palette.textPrimary }
        }

        val entiere = largeurEtiquette(0.0)
        assertTrue("l'étiquette n'est pas dessinée", entiere > 40)
        for (centieme in 0..100 step 5) {
            assertTrue(
                "l'étiquette est couverte à $centieme % de la bande",
                abs(largeurEtiquette(centieme / 100.0) - entiere) <= 2,
            )
        }
    }

    /** Rien à montrer : un message, et pas une bande vide qu'on prendrait pour une panne. */
    @Test
    fun `sans profil le champ porte son message`() {
        val image = ProfileRenderer.render(
            320,
            140,
            ProfileFieldModel(
                window = Guidance.profileToFinish(route.copy(profile = null), 0.0),
                emptyMessage = "Pas d'itinéraire",
            ),
            palette,
        )
        val encre = (0 until image.width).sumOf { x ->
            (0 until image.height).count { y -> image.getPixel(x, y) != 0 }
        }
        assertTrue("le champ vide ne porte aucun texte", encre > 0)
    }
}
