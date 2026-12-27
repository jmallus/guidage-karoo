package io.github.jmallus.guidage.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import io.github.jmallus.guidage.core.Contrast
import io.github.jmallus.guidage.core.FisheyeScale
import io.github.jmallus.guidage.core.Format
import io.github.jmallus.guidage.core.ProfilePoint
import io.github.jmallus.guidage.core.ProfileWindow
import io.github.jmallus.guidage.core.Rejointe
import io.github.jmallus.guidage.core.RouteClimb
import io.github.jmallus.guidage.core.RoutePoi
import io.github.jmallus.guidage.core.Units
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Données prêtes à dessiner pour le champ « profil à venir ». */
data class ProfileFieldModel(
    val window: ProfileWindow,
    /** Côtes de l'itinéraire, pour surligner celles visibles dans la fenêtre. */
    val climbs: List<RouteClimb> = emptyList(),
    /** Points d'intérêt de l'itinéraire, jalonnés sur la bande quand ils sont devant. */
    val pois: List<RoutePoi> = emptyList(),
    /** Texte du dénivelé positif restant sur la fenêtre, ex. « +120 m ». */
    val ascentLabel: String? = null,
    /** Texte de la distance restante, ex. « 41,2 km ». */
    val rangeLabel: String? = null,
    /**
     * Où se trouve le coureur, en distance depuis le départ de l'itinéraire.
     *
     * La fenêtre commence un peu **avant** lui, de sorte que sa marque ne soit pas collée au
     * bord : une marque posée sur le bord se confond avec le cadre, et l'on ne sait plus si
     * la silhouette commence sous les roues ou si elle est coupée. Le court bout de terrain
     * déjà parcouru qu'on voit alors n'est pas perdu — c'est la pente dont on sort.
     */
    val positionDistance: Double? = null,
    /**
     * Ce que le coureur a au compteur, écrit dans une étiquette au-dessus de sa marque —
     * « 27,1 », dans l'unité que l'axe porte déjà. Null pour ne pas l'écrire.
     */
    val positionLabel: String? = null,
    /** Message affiché quand il n'y a rien à montrer. */
    val emptyMessage: String? = null,
    /**
     * Vrai pour l'échelle comprimée au loin, faux pour une échelle régulière.
     *
     * La compression répond à « qu'est-ce qui reste » et vaut sur tout le parcours restant.
     * Sur une fenêtre courte, elle n'a plus rien à faire tenir et écrase le fond de la
     * fenêtre pour rien : c'est alors une échelle régulière qu'il faut, et la question posée
     * n'est plus la même — « qu'est-ce qui arrive ».
     */
    val compressed: Boolean = true,
    /** Unités du coureur, pour graduer l'axe rondement. */
    val units: Units = Units.METRIC,
    /**
     * La côte sur laquelle la fenêtre s'est cadrée, du pied au sommet, ou null.
     *
     * Le bandeau du tableau de bord bascule dessus tant qu'on la monte, comme le ClimbPro du
     * Karoo : la silhouette prend alors les couleurs de pente, tronçon par tronçon, parce que
     * c'est la question du moment — où est le passage dur, et combien en reste-t-il.
     */
    val climbZoom: RouteClimb? = null,
    /**
     * La portion de la côte que détaillent les cases de pente, depuis le départ (m) : une
     * fenêtre glissante, à son échelle à elle, plus fine que celle du profil.
     */
    val climbDetail: ClosedFloatingPointRange<Double>? = null,
    /**
     * L'écart entre le compteur du coureur et sa distance le long de l'itinéraire (m) :
     * les kilomètres de l'axe à échelle régulière sont ceux du compteur, détours compris.
     */
    val decalageCompteur: Double = 0.0,
    /**
     * La portion de trace contournée par un reroutage, et la longueur du détour qui la
     * remplace. Son relief est celui d'une route qu'on ne roule pas : elle est masquée.
     */
    val rejointe: Rejointe? = null,
    /** « rejointe · 1,2 km », écrit au-dessus de la portion masquée. */
    val rejointeLabel: String? = null,
    /**
     * Le rapport engagé, « 50×17 », écrit dans le coin haut droit sur le jaune de l'itinéraire ;
     * null pour ne pas l'écrire. Le tableau gravel, Ride + Climb dans une côte et le profil de
     * montée le portent ; le « Profil à venir » non.
     */
    val rapport: String? = null,
    /**
     * La puissance sur 3 s et la fréquence cardiaque, écrites à gauche du rapport, chacune sur
     * la couleur de sa zone. Le profil de montée seul les porte, et hors côte seulement : le
     * tableau gravel et Ride + Climb les affichent déjà dans leurs cases. Vide pour ne rien écrire.
     */
    val mesures: List<Mesure> = emptyList(),
) {
    /** Vrai quand des cartouches prennent le coin haut droit : rapport ou mesures. */
    internal val cartouches: Boolean get() = rapport != null || mesures.isNotEmpty()
}

/** Une valeur en cartouche, et la couleur de sa zone ; sans zone, le cartouche reste clair. */
data class Mesure(val texte: String, val fond: Int? = null)

/**
 * Dessine le profil altimétrique à venir dans un bitmap aux dimensions du champ.
 *
 * Glance ne sait pas dessiner de courbe : le champ est donc rendu sur un Canvas puis
 * envoyé au système sous forme d'image.
 *
 * L'échelle horizontale n'est pas proportionnelle mais logarithmique (voir [FisheyeScale]) :
 * la bande couvre tout ce qui reste à parcourir, du premier mètre à l'arrivée, en donnant au
 * premier plan une largeur qu'une échelle régulière lui refuserait. C'est ce qui a permis de
 * retirer le réglage de portée : il n'y a plus de choix à faire entre voir la rampe et voir
 * la journée.
 *
 * Le prix en est que la silhouette lointaine est une **crête** et non une courbe : une
 * colonne de pixels y couvre parfois deux kilomètres, dont on retient le point le plus haut.
 * Un sommet ne peut donc pas disparaître entre deux colonnes, mais un col suivi d'une
 * descente courte se lit comme un plateau. À cette échelle, c'est ce qu'on veut savoir.
 */
object ProfileRenderer {

    fun render(
        width: Int,
        height: Int,
        model: ProfileFieldModel,
        palette: Palette,
        encreMinimaleMm: Float = Lisibilite.ENCRE_MINIMALE_MM,
    ): Bitmap {
        val bitmap = Bitmap.createBitmap(max(width, 1), max(height, 1), Bitmap.Config.ARGB_8888)
        draw(
            Canvas(bitmap),
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            model,
            palette,
            encreMinimaleMm,
        )
        return bitmap
    }

    /**
     * Le même profil, dessiné dans une zone d'un canevas plutôt que dans une image à lui.
     *
     * C'est ce qui permet au tableau de bord de porter ce champ en bandeau sans le composer
     * dans un bitmap intermédiaire : une image de plus par seconde, et surtout une seconde
     * écriture du profil, qui aurait dérivé de celle-ci.
     */
    fun draw(
        canvas: Canvas,
        area: RectF,
        model: ProfileFieldModel,
        palette: Palette,
        encreMinimaleMm: Float = Lisibilite.ENCRE_MINIMALE_MM,
    ) {
        val padding = (min(area.width(), area.height()) * 0.04f).coerceIn(2f, 8f)
        if (!model.cartouches) {
            drawProfil(canvas, area, model, palette, encreMinimaleMm).etiquette
                ?.let { drawPositionLabel(canvas, it, area.left + padding, area.right - padding, palette) }
            return
        }
        // Les cartouches prennent le coin haut droit, là où le profil écrit le rang d'une côte :
        // le rang est alors retiré du profil et écrit à leur gauche.
        val rang = model.rangeLabel
        val (finLibelle, etiquette) = drawProfil(canvas, area, model.copy(rangeLabel = null), palette, encreMinimaleMm)
        // De droite à gauche : le rapport, sur le jaune de l'itinéraire, puis les mesures dans
        // l'ordre inverse, pour qu'elles se lisent puissance, cœur, rapport.
        val cartouches = listOfNotNull(model.rapport?.let { Mesure(it, KarooColors.LEMON_YELLOW) }) +
            model.mesures.asReversed()
        // Les cartouches rétrécissent plutôt que de couvrir la distance et le dénivelé écrits à
        // gauche : relevé au simulateur, trois cartouches à leur taille mangeaient « +78 m ».
        val hauteurPleine = hauteurCartouche(area, encreMinimaleMm, enTeteRapport(area))
        fun largeur(h: Float) = cartouches.sumOf { 2.0 * positionLabelHalfWidth(it.texte, h) }.toFloat() +
            (cartouches.size - 1) * h * ECART_CARTOUCHES
        // La distance parcourue compte comme un libellé de gauche : sa place lui est gardée.
        val finEtiquette = etiquette
            ?.let { area.left + padding + 2 * positionLabelHalfWidth(it.texte, it.hauteur) }
            ?: area.left
        val dispo = area.right - padding - max(finLibelle, finEtiquette) - hauteurPleine * ECART_CARTOUCHES * 2
        val hauteur = if (largeur(hauteurPleine) > dispo && dispo > 0f) {
            hauteurPleine * dispo / largeur(hauteurPleine)
        } else {
            hauteurPleine
        }
        var droite: Float? = null
        var derniere: RectF? = null
        cartouches.forEach { c ->
            val fond = c.fond ?: palette.textPrimary
            // L'encre sombre du compteur sur un fond clair, comme le rapport ; du blanc sinon.
            val encre = if (Contrast.bestTextColor(fond) == Contrast.WHITE) Contrast.WHITE else POSITION_LABEL_INK
            val b = drawCornerLabel(canvas, area, c.texte, fond, encreMinimaleMm, droite = droite, encre = encre, hauteurImposee = hauteur)
            droite = b.left - b.height() * ECART_CARTOUCHES
            derniere = b
        }
        val boite = derniere ?: return
        // L'étiquette s'arrête contre les cartouches au lieu de passer dessous : relevé en
        // sortie, la distance disparaissait dès que la marque approchait du bord droit.
        etiquette?.let {
            drawPositionLabel(canvas, it, area.left + padding, boite.left - boite.height() * ECART_CARTOUCHES, palette)
        }
        // Le rang ne s'écrit que s'il tient entre le libellé de gauche et les cartouches.
        rang?.takeIf {
            val corps = Paint().apply { textSize = boite.height(); typeface = Typeface.DEFAULT_BOLD }
            boite.left - boite.height() * 0.4f - corps.measureText(it) >= finLibelle + boite.height() * ECART_CARTOUCHES
        }?.let {
            val corps = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textSize = boite.height()
                typeface = Typeface.DEFAULT_BOLD
                color = palette.textPrimary
                textAlign = Paint.Align.RIGHT
            }
            canvas.drawText(it, boite.left - boite.height() * 0.4f, boite.bottom - boite.height() * 0.2f, corps)
        }
    }

    /** Ce que le profil laisse à écrire dans l'en-tête, une fois les cartouches placés. */
    private data class EnTete(
        /** Où finit le libellé de gauche. */
        val finLibelle: Float,
        /** L'étiquette de position, ou null s'il n'y en a pas. */
        val etiquette: Etiquette? = null,
    )

    /** L'étiquette de position : son texte, l'aplomb de la marque, son bas et sa hauteur. */
    private data class Etiquette(val texte: String, val x: Float, val bas: Float, val hauteur: Float)

    /**
     * Dessine tout sauf l'étiquette de position, rendue à l'appelant : sa place dépend des
     * cartouches, qui se placent après.
     */
    private fun drawProfil(
        canvas: Canvas,
        area: RectF,
        model: ProfileFieldModel,
        palette: Palette,
        encreMinimaleMm: Float,
    ): EnTete {
        val width = area.width()
        val height = area.height()
        val padding = (min(width, height) * 0.04f).coerceIn(2f, 8f)
        // Les textes ne descendent pas sous le plancher : ils sont écrits assez gros pour être
        // lus, ou pas écrits du tout. Le corps se déduit de la hauteur d'encre voulue, jamais
        // de la place qui reste — c'est l'inversion de règle qui rendait le bandeau illisible.
        val corpsMinimal = Lisibilite.corpsPourCapitale(encreMinimaleMm)
        val labelSize = max((height * 0.16f).coerceAtMost(26f), corpsMinimal)
        val tickSize = max(labelSize * TICK_TEXT_RATIO, corpsMinimal)
        // Les chiffres de l'axe ne s'écrivent que si la bande peut les porter à cette taille,
        // la silhouette gardant sa part. Sinon les traits restent seuls : ils disent la
        // compression de l'échelle, qui est l'essentiel, et n'occupent aucune hauteur de texte.
        val labelled = height >= tickSize * LABELLED_AXIS_HEIGHTS
        // Dans une côte, la ligne sous le profil porte des cases de pente, plus hautes que les
        // chiffres de l'axe.
        val axis = when {
            model.climbZoom != null -> tickSize * GRADE_TILE_HEIGHT
            labelled -> TICK_LENGTH + tickSize * 1.35f
            else -> TICK_LENGTH
        }

        // Les libellés du haut disparaissent avec la même règle que les chiffres de l'axe.
        val entetes = height >= labelSize * ENTETE_HEIGHTS
        // L'étiquette de position est plus grosse que les libellés : l'en-tête s'élargit d'autant
        // quand elle s'y pose, sans quoi elle déborderait du champ par le haut.
        //
        // L'en-tête du zoom de côte grossit de même : distance et dénivelé jusqu'au sommet sont
        // alors ce qu'on vient chercher sur le bandeau.
        //
        // Avec le rapport engagé, l'en-tête prend les corps du tableau de guidage : distance au
        // compteur ou au sommet et rapport s'y lisent d'aussi loin.
        val grosEnTete = model.positionLabel != null || model.climbZoom != null
        val enTeteBase = if (grosEnTete) labelSize * POSITION_LABEL_SCALE else labelSize
        val enTete = if (model.cartouches) max(enTeteBase, enTeteRapport(area)) else enTeteBase
        // La ligne où s'appuient les libellés du haut, et sous elle le haut du tracé. Le rapport
        // engagé, en cartouche dans le coin, touchait la crête dès qu'un sommet montait au bord :
        // le tracé descend alors sous l'en-tête, les libellés restant à leur place. Les points
        // d'intérêt descendent moins que la silhouette : leurs marques restent juste sous
        // l'en-tête, où l'œil les cherche, au lieu de suivre la crête.
        val topEnTete = area.top + padding + if (entetes) enTete else 0f
        val avecRapport = entetes && model.cartouches
        val topPoi = topEnTete + if (avecRapport) labelSize * ECART_POI_SOUS_RAPPORT else 0f
        val top = topEnTete + if (avecRapport) labelSize * ECART_SOUS_RAPPORT else 0f
        val bottom = area.bottom - padding - axis
        val left = area.left + padding
        val right = area.right - padding

        val scale = FisheyeScale(model.window.distanceSpan, compressed = model.compressed)
        if (model.window.isEmpty || !scale.usable || bottom <= top || right <= left) {
            drawEmpty(canvas, area, model.emptyMessage, palette)
            return EnTete(area.left)
        }

        val positionX = model.positionDistance
            ?.let { left + (scale.fractionAt(it - model.window.start) * (right - left)).toFloat() }
            ?.coerceIn(left, right)
            ?: left

        // L'étiquette de position tient dans l'en-tête ; sans en-tête, elle ne s'écrit pas.
        val etiquette = model.positionLabel?.takeIf { entetes }

        // La portion que détaillent les cases, en aplat jaune pâle au-dessus de la silhouette :
        // posé avant elle, il n'en reste visible que le ciel. C'est lui qui relie les deux
        // échelles — sans lui, rien ne dirait que les six cases ne couvrent qu'un bout de côte.
        model.climbZoom?.let { cote ->
            val detail = model.climbDetail ?: (cote.startDistance..cote.endDistance)
            drawDetailBand(canvas, model.window, detail, scale, left, top, right, bottom)
        }
        drawProfile(canvas, model, scale, left, top, right, bottom, positionX, palette)
        // Cadré sur une côte, le voile qui en marque l'étendue couvrirait toute la bande, et sa
        // pente moyenne est déjà écrite dans l'en-tête.
        if (model.climbZoom == null) {
            drawClimbMarkers(canvas, model, scale, left, top, right, bottom, labelSize, palette)
        }
        drawPoiMarkers(canvas, model, scale, left, topPoi, right, bottom)
        if (model.climbZoom == null) model.rejointe?.let { drawRejointe(canvas, model, it, scale, left, top, right, bottom, labelSize) }
        val cote = model.climbZoom
        if (cote != null) {
            // Dans une côte, la ligne sous le profil porte la pente de chaque tronçon plutôt que
            // les kilomètres : la distance au sommet est déjà dans l'en-tête, et c'est la pente
            // du morceau qui vient qu'on cherche — comme sur le ClimbPro du Karoo.
            val detail = model.climbDetail ?: (cote.startDistance..cote.endDistance)
            drawGradeRow(canvas, detail, troncons(cote, model.window.points), left, right, bottom, tickSize)
        } else {
            drawAxis(canvas, model, scale, left, right, bottom, tickSize, labelled, palette)
        }
        // Le trait de position remonte jusqu'à son étiquette, par-dessus l'écart.
        drawPositionMarker(canvas, positionX, if (etiquette != null) topEnTete else top, bottom)
        var finLibelle = area.left
        if (entetes) {
            val corpsEnTete = if (model.climbZoom != null) enTete else labelSize
            finLibelle = drawLabels(canvas, model, left, right, topEnTete, corpsEnTete, palette)
        }
        return EnTete(finLibelle, etiquette?.let { Etiquette(it, positionX, topEnTete, enTete) })
    }

    /**
     * L'étiquette de position : une boîte claire aux coins ronds, posée sur l'en-tête à
     * l'aplomb de la marque, et le nombre en sombre dedans — le dessin du profil natif.
     *
     * Elle est retenue entre [left] et [right] — le cadre, ou le premier cartouche — quand la
     * marque approche d'un bord ; le trait, lui, reste à l'aplomb, et c'est la boîte qui glisse.
     */
    private fun drawPositionLabel(
        canvas: Canvas,
        etiquette: Etiquette,
        left: Float,
        right: Float,
        palette: Palette,
    ) {
        val (label, positionX, bas, hauteur) = etiquette
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = POSITION_LABEL_INK
            textSize = hauteur * POSITION_LABEL_RATIO
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        val demi = positionLabelHalfWidth(label, hauteur)
        // Sur un champ trop étroit pour l'étiquette, le bord gauche l'emporte.
        val centre = positionX.coerceIn(left + demi, max(left, right - 2 * demi) + demi)
        val boite = RectF(centre - demi, bas - hauteur, centre + demi, bas)
        val rayon = hauteur * POSITION_LABEL_CORNER
        canvas.drawRoundRect(
            boite,
            rayon,
            rayon,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = palette.textPrimary
            },
        )
        canvas.drawText(label, centre, boite.centerY() - (text.descent() + text.ascent()) / 2f, text)
    }

    /**
     * Une étiquette aux dimensions exactes de celle du coureur — même corps, même hauteur,
     * mêmes marges et mêmes coins —, posée dans le coin haut droit du bandeau, sur [fond].
     * Le tableau gravel y écrit le rapport engagé. Rend la boîte, pour qui doit s'y aligner.
     */
    internal fun drawCornerLabel(
        canvas: Canvas,
        area: RectF,
        label: String,
        fond: Int,
        encreMinimaleMm: Float = Lisibilite.ENCRE_MINIMALE_MM,
        /** Une hauteur plus grande que celle de l'étiquette du compteur, quand il en faut une. */
        hauteurMin: Float = 0f,
        /** Le bord droit de l'étiquette ; null pour le bord droit du bandeau. */
        droite: Float? = null,
        encre: Int = POSITION_LABEL_INK,
        /** La hauteur à prendre, au lieu de celle qui se déduit du champ. */
        hauteurImposee: Float? = null,
    ): RectF {
        val padding = (min(area.width(), area.height()) * 0.04f).coerceIn(2f, 8f)
        val hauteur = hauteurImposee ?: hauteurCartouche(area, encreMinimaleMm, hauteurMin)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = encre
            textSize = hauteur * POSITION_LABEL_RATIO
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        val demi = positionLabelHalfWidth(label, hauteur)
        val bord = droite ?: (area.right - padding)
        val haut = area.top + padding
        val boite = RectF(bord - 2 * demi, haut, bord, haut + hauteur)
        val rayon = hauteur * POSITION_LABEL_CORNER
        canvas.drawRoundRect(boite, rayon, rayon, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = fond })
        canvas.drawText(label, boite.centerX(), boite.centerY() - (text.descent() + text.ascent()) / 2f, text)
        return boite
    }

    /** La hauteur d'une étiquette de coin : celle de l'étiquette du compteur, au moins [hauteurMin]. */
    private fun hauteurCartouche(area: RectF, encreMinimaleMm: Float, hauteurMin: Float): Float {
        val labelSize = max((area.height() * 0.16f).coerceAtMost(26f), Lisibilite.corpsPourCapitale(encreMinimaleMm))
        return max(labelSize * POSITION_LABEL_SCALE, hauteurMin)
    }

    /**
     * La hauteur de l'en-tête quand le rapport y est écrit : celle du titre du tableau de
     * guidage, ENTETE_RAPPORT px pour 478 px de large, sans dépasser une part de la hauteur
     * du champ, qui doit garder sa silhouette.
     */
    private fun enTeteRapport(area: RectF): Float =
        min(ENTETE_RAPPORT * area.width() / LARGEUR_REF, area.height() * ENTETE_RAPPORT_PART_MAX)

    /** Demi-largeur de l'étiquette de position, le blanc autour du nombre compris. */
    private fun positionLabelHalfWidth(label: String, labelSize: Float): Float {
        val text = Paint().apply {
            textSize = labelSize * POSITION_LABEL_RATIO
            typeface = Typeface.DEFAULT_BOLD
        }
        return text.measureText(label) / 2f + labelSize * POSITION_LABEL_PADDING
    }

    /**
     * La silhouette, à la manière du profil natif du Karoo : devant le coureur, un aplat du
     * jaune de l'itinéraire, voilé, sous une crête du même jaune, franc ; derrière lui, la
     * crête seule, en blanc, sans aplat.
     *
     * Elle a porté les couleurs de pente du Karoo, colonne par colonne, et les a perdues sur
     * demande après une sortie : sur la bande, elles faisaient une mosaïque là où l'on cherche
     * une forme. La pente se lit à la silhouette, et la pente moyenne d'une côte s'écrit
     * au-dessus d'elle — c'est ce chiffre-là qu'on regarde, pas une teinte à décoder.
     *
     * La crête reste calculée colonne de pixels par colonne, et non segment par segment :
     * sous une échelle comprimée, cent segments du relevé tombent dans la même colonne, et
     * c'est le point le plus haut qu'elle couvre qui fait sa hauteur — un sommet ne peut pas
     * disparaître entre deux colonnes.
     */
    private fun drawProfile(
        canvas: Canvas,
        model: ProfileFieldModel,
        scale: FisheyeScale,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        positionX: Float,
        palette: Palette,
    ) {
        val window = model.window
        val points = window.points
        val elevationSpan = window.elevationSpan.takeIf { it > 0 } ?: return
        val first = ceil(left).toInt()
        val columns = (floor(right).toInt() - first).coerceAtLeast(1)

        fun y(elevation: Double) =
            bottom - ((elevation - window.minElevation) / elevationSpan * (bottom - top)).toFloat()

        val xs = FloatArray(columns) { first + it + 0.5f }
        val ys = FloatArray(columns)
        for (column in 0 until columns) {
            val from = window.start + scale.distanceAt(column.toDouble() / columns)
            val to = window.start + scale.distanceAt((column + 1).toDouble() / columns)
            // Au moins un pixel de relief, toujours : sur un plat au bas de l'échelle, la
            // silhouette se trouerait précisément là où le terrain est le plus régulier.
            ys[column] = min(y(crest(points, from, to)), bottom - 1f)
        }

        // La coupure entre le fait et le restant est à l'aplomb du coureur, pas au bord de la
        // colonne qui le porte : la marque de position s'y pose, et l'aplat doit partir d'elle.
        val split = (positionX - first).toInt().coerceIn(0, columns - 1)
        val devant = Path().apply {
            moveTo(positionX, ys[split])
            for (column in split until columns) lineTo(xs[column], ys[column])
        }
        val cote = model.climbZoom
        if (cote != null) {
            // Pas de crête : le Climber du Karoo n'en trace pas, la limite des aplats la dessine.
            drawGradeFill(canvas, window, cote, model.climbDetail, scale, xs, ys, first, left, right, bottom, positionX)
        } else {
            val aplat = Path(devant).apply {
                lineTo(xs[columns - 1], bottom)
                lineTo(positionX, bottom)
                close()
            }
            canvas.drawPath(
                aplat,
                Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.FILL
                    color = FILL
                },
            )
            canvas.drawPath(devant, crestPaint(CREST, CREST_WIDTH))
        }

        if (split > 0) {
            val derriere = Path().apply {
                moveTo(xs[0], ys[0])
                for (column in 1..split) lineTo(xs[column], ys[column])
                lineTo(positionX, ys[split])
            }
            // Dans une côte, les hachures aux couleurs de pente remplissent déjà cette part.
            if (cote == null) {
                val fait = Path(derriere).apply {
                    lineTo(positionX, bottom)
                    lineTo(xs[0], bottom)
                    close()
                }
                drawFait(canvas, fait, xs[0], positionX, top, bottom)
            }
            canvas.drawPath(derriere, crestPaint(palette.textPrimary, BEHIND_WIDTH))
        }
    }

    /** Les remplissages proposés pour la part déjà parcourue, le temps de la planche. */
    internal enum class RemplissageFait { AUCUN, HACHURES, GRIS, PLEIN }

    /** Celui que le rendu emploie ; la planche du simulateur le fait varier. */
    internal var remplissageFait = RemplissageFait.HACHURES

    /** Remplit sous la crête la part déjà parcourue, hors côte. */
    private fun drawFait(canvas: Canvas, forme: Path, gauche: Float, droite: Float, haut: Float, bas: Float) {
        val aplat = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        when (remplissageFait) {
            RemplissageFait.AUCUN -> Unit
            RemplissageFait.GRIS -> canvas.drawPath(forme, aplat.apply { color = FAIT_GRIS })
            RemplissageFait.PLEIN -> canvas.drawPath(forme, aplat.apply { color = FILL })
            RemplissageFait.HACHURES -> {
                val hachure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    style = Paint.Style.STROKE
                    strokeWidth = HATCH_WIDTH
                    color = FILL
                }
                canvas.save()
                canvas.clipPath(forme)
                var trait = gauche - (bas - haut)
                while (trait < droite) {
                    canvas.drawLine(trait, bas, trait + (bas - haut), haut, hachure)
                    trait += HATCH_STEP
                }
                canvas.restore()
            }
        }
    }

    /**
     * L'aplat d'une côte en couleurs de pente, à la manière du ClimbPro du Karoo.
     *
     * La côte est découpée en tronçons de longueur ronde (voir [troncons]), chacun peint à
     * la couleur de sa pente propre. Des tronçons et non des colonnes : la mosaïque colonne par
     * colonne est ce qui avait fait retirer les couleurs du bandeau ordinaire, alors qu'une
     * poignée de marches se lit d'un coup d'œil — le passage à 9 % dans quatre cents mètres.
     *
     * Ce qui est monté passe au gris, comme sur l'appareil : sa pente n'est plus une question.
     */
    private fun drawGradeFill(
        canvas: Canvas,
        window: ProfileWindow,
        climb: RouteClimb,
        detail: ClosedFloatingPointRange<Double>?,
        scale: FisheyeScale,
        xs: FloatArray,
        ys: FloatArray,
        first: Int,
        left: Float,
        right: Float,
        bottom: Float,
        positionX: Float,
    ) {
        fun x(distance: Double) =
            (left + scale.fractionAt(distance - window.start) * (right - left)).toFloat().coerceIn(left, right)
        fun crestAt(x: Float) = ys[(x - first).toInt().coerceIn(0, ys.size - 1)]

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val hachure = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = HATCH_WIDTH
        }
        // Le profil montre toute la côte : à cent mètres, un col se peignait en soixante bandes
        // d'un pixel ou deux, la mosaïque qui avait fait retirer les couleurs du bandeau. Ses
        // tronçons s'allongent donc avec la côte — seize au plus —, quand les cases, dessous,
        // gardent les cent mètres de leur fenêtre.
        val pas = PROFILE_GRADE_STEPS.firstOrNull { ceil(climb.length / it) <= MAX_PROFILE_SEGMENTS }
            ?: PROFILE_GRADE_STEPS.last()
        // Les tronçons voisins de même couleur ne font qu'un aplat : peints un à un, ils
        // laissaient entre eux la couture d'un pixel que l'anticrénelage dessine au bord de
        // chaque forme, et le profil se lisait rayé de traits verticaux.
        val aplats = tronconsDuProfil(climb, window.points, pas, detail).fold(mutableListOf<Troncon>()) { acc, t ->
            val dernier = acc.lastOrNull()
            if (dernier != null && climbColor(dernier.pente) == climbColor(t.pente)) {
                acc[acc.lastIndex] = Troncon(dernier.debut, t.fin, t.pente)
            } else {
                acc += t
            }
            acc
        }
        for ((debut, fin, pente) in aplats) {
            val xa = x(debut)
            val xb = x(fin)
            if (xb <= xa) continue
            val troncon = Path().apply {
                moveTo(xa, bottom)
                lineTo(xa, crestAt(xa))
                for (column in xs.indices) if (xs[column] > xa && xs[column] < xb) lineTo(xs[column], ys[column])
                lineTo(xb, crestAt(xb))
                lineTo(xb, bottom)
                close()
            }
            // Le tronçon sous les roues est coupé à l'aplomb du coureur : hachuré derrière, de
            // la couleur de sa pente, comme sur le Climber ; plein devant.
            val couleur = climbColor(pente)
            canvas.save()
            canvas.clipPath(troncon)
            canvas.clipRect(left, 0f, positionX, bottom)
            hachure.color = couleur
            var trait = xa - (bottom - crestAt(xa))
            while (trait < xb) {
                canvas.drawLine(trait, bottom, trait + (bottom - 0f), 0f, hachure)
                trait += HATCH_STEP
            }
            canvas.restore()
            canvas.save()
            canvas.clipRect(positionX, 0f, right, bottom)
            paint.color = couleur
            canvas.drawPath(troncon, paint)
            canvas.restore()
        }
    }

    /**
     * Les tronçons qui colorent le profil d'une côte : longs sur la côte entière, de cent mètres
     * sur la portion que détaillent les cases.
     *
     * Sur le vélo, le profil d'un col se peignait par tronçons de cinq cents mètres et les cases
     * dessous par cent mètres : une case à 8,0 se trouvait sous un aplat jaune à 6 %, et les deux
     * se contredisaient. Sous la bande pâle des cases, le profil prend donc leurs tronçons à
     * elles, et leurs couleurs ; au-delà, il garde les siens, pour ne pas redevenir mosaïque.
     */
    internal fun tronconsDuProfil(
        climb: RouteClimb,
        points: List<ProfilePoint>,
        pas: Double,
        detail: ClosedFloatingPointRange<Double>?,
    ): List<Troncon> {
        val larges = troncons(climb, points, pas)
        if (detail == null || pas <= GRADE_SEGMENT_METERS) return larges
        val fins = troncons(climb, points, GRADE_SEGMENT_METERS)
            .filter { it.fin > detail.start && it.debut < detail.endInclusive }
        if (fins.isEmpty()) return larges
        val a = fins.first().debut
        val b = fins.last().fin
        val dehors = larges.flatMap { t ->
            when {
                t.fin <= a || t.debut >= b -> listOf(t)
                else -> listOfNotNull(
                    Troncon(t.debut, a, t.pente).takeIf { t.debut < a },
                    Troncon(b, t.fin, t.pente).takeIf { t.fin > b },
                )
            }
        }
        return (dehors + fins).sortedBy { it.debut }
    }

    /** Un tronçon de côte : où il commence et finit, depuis le départ (m), et sa pente (%). */
    internal data class Troncon(val debut: Double, val fin: Double, val pente: Double)

    /**
     * La côte découpée en tronçons de cent mètres, comptés depuis son pied.
     *
     * Toujours cent mètres, quelle que soit la côte : c'est la fenêtre du zoom qui s'ajuste
     * — elle n'en montre que seize à la fois —, et un « 9 » se lit ainsi toujours « 9 % sur les
     * cent mètres qui viennent ». Les bornes partent du pied et non du coureur, pour qu'un
     * tronçon ne change pas de pente à mesure qu'on avance. Un reste de moins d'un demi-pas
     * rejoint le dernier tronçon plutôt que de faire un bout de couleur trop étroit.
     */
    internal fun troncons(climb: RouteClimb, points: List<ProfilePoint>, pas: Double = GRADE_SEGMENT_METERS): List<Troncon> {
        if (climb.length <= 0.0) return emptyList()
        val bornes = mutableListOf(climb.startDistance)
        var suivante = climb.startDistance + pas
        while (suivante < climb.endDistance - pas / 2) {
            bornes += suivante
            suivante += pas
        }
        bornes += climb.endDistance
        return bornes.zipWithNext { debut, fin ->
            Troncon(debut, fin, (interpolate(points, fin) - interpolate(points, debut)) / (fin - debut) * 100.0)
        }
    }

    /**
     * Les couleurs de pente du Climber du Karoo, de la plus douce à la plus raide, et les
     * seuils qui les séparent (%).
     *
     * Relevées sur la légende que Hammerhead publie pour son Climber — les seuils y sont écrits,
     * les teintes lues sur l'image, hors reflet. Ce ne sont pas les couleurs des zones de
     * puissance, que Barberfish appliquait aux pentes : le Karoo a une palette à lui, plus
     * sourde, où 5 % est un jaune olive et non un vert menthe.
     */
    internal val CLIMB_COLORS = listOf(
        0xFF74BE96.toInt(), // moins de 2 % — vert menthe
        0xFF489A78.toInt(), // 2 à 4,9 % — vert
        0xFFCCC344.toInt(), // 5 à 7,9 % — jaune olive
        0xFFC9876A.toInt(), // 8 à 10,9 % — saumon
        0xFFC95A33.toInt(), // 11 à 13,9 % — orange
        0xFFA8302A.toInt(), // 14 à 19,9 % — rouge
        0xFFA0339A.toInt(), // 20 % et plus — violet
    )
    private val CLIMB_THRESHOLDS = listOf(2.0, 5.0, 8.0, 11.0, 14.0, 20.0)

    /** Le rang de la première couleur, l'orange, sur laquelle la pente s'écrit en blanc. */
    private const val CLIMB_WHITE_INK_FROM = 4

    /** La couleur d'un tronçon de côte, à une décimale près comme le chiffre de sa case. */
    internal fun climbColor(grade: Double): Int {
        val arrondi = Math.round(grade * 10.0) / 10.0
        return CLIMB_COLORS[CLIMB_THRESHOLDS.count { arrondi >= it }]
    }

    /**
     * L'encre d'une case de pente : noire jusqu'au saumon, blanche à partir de l'orange, comme
     * sur la légende du Karoo. Pas de mesure de contraste ici : elle donnait du blanc sur le
     * vert, que le Karoo écrit en noir, et c'est à lui que la case doit ressembler.
     */
    internal fun climbInk(grade: Double): Int =
        if (CLIMB_COLORS.indexOf(climbColor(grade)) >= CLIMB_WHITE_INK_FROM) 0xFFFFFFFF.toInt() else GRADE_TILE_INK

    /**
     * Les cases de pente sous le profil, une par tronçon, à la manière du Climber du Karoo :
     * l'aplat de la couleur du tronçon, bordé de noir, et la pente à une décimale en noir.
     *
     * Toutes les cases visibles sont posées, même celle qu'on a derrière soi, coupée au bord :
     * c'est la rangée entière qui fait règle. Un chiffre qui ne tient pas dans sa case — une
     * case tronquée au bord — ne s'écrit pas.
     */
    private fun drawGradeRow(
        canvas: Canvas,
        detail: ClosedFloatingPointRange<Double>,
        troncons: List<Troncon>,
        left: Float,
        right: Float,
        bottom: Float,
        tickSize: Float,
    ) {
        val etendue = (detail.endInclusive - detail.start).takeIf { it > 0.0 } ?: return
        // Sans butée : une case qui sort à gauche garde sa vraie position, et son chiffre avec.
        fun x(distance: Double) = (left + (distance - detail.start) / etendue * (right - left)).toFloat()
        val haut = bottom + GRADE_TILE_GAP
        val bas = bottom + tickSize * GRADE_TILE_HEIGHT
        val fond = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val bord = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = GRADE_TILE_BORDER
            color = GRADE_TILE_INK
        }
        // Le corps se règle sur une case entière, pour qu'un « 10,5 » y tienne ; il ne dépasse
        // pas la hauteur de la case, ni ne descend sous le plancher.
        val largeurCase = (right - left) * (GRADE_SEGMENT_METERS / etendue).toFloat()
        val etalon = Lisibilite.pinceau(tickSize, 0).measureText("10,5")
        val corps = (tickSize * largeurCase * GRADE_LABEL_FILL / etalon)
            .coerceIn(Lisibilite.corpsPourCapitale(), (bas - haut) * 0.8f)
        val text = Lisibilite.pinceau(corps, GRADE_TILE_INK).apply { textAlign = Paint.Align.CENTER }
        val ligne = (haut + bas) / 2f - (text.descent() + text.ascent()) / 2f
        // La rangée est coupée aux bords du bandeau, et chaque case y est posée à sa vraie place,
        // chiffre compris : celle qui sort à gauche glisse hors de l'écran avec sa pente, au lieu
        // de la perdre d'un coup dès qu'elle n'était plus entière — c'était le cas quand le
        // chiffre se centrait sur la part visible et disparaissait faute de place.
        canvas.save()
        canvas.clipRect(left, haut - GRADE_TILE_BORDER, right, bas + GRADE_TILE_BORDER)
        troncons.forEach { troncon ->
            val xa = x(troncon.debut)
            val xb = x(troncon.fin)
            if (xb <= left || xa >= right || xb - xa < 1f) return@forEach
            val case = RectF(xa, haut, xb, bas)
            fond.color = climbColor(troncon.pente)
            canvas.drawRect(case, fond)
            canvas.drawRect(case, bord)
            val chiffre = String.format(Locale.getDefault(), "%.1f", troncon.pente)
            // Le test se fait sur la case entière, non sur sa part visible. Une case trop étroite
            // pour le corps commun — le dernier tronçon d'une côte, souvent plus court que cent
            // mètres — écrit sa pente plus petit, jusqu'au plancher de lisibilité, au lieu de
            // rester vide : une case sans chiffre a été prise pour une panne.
            val largeurUtile = xb - xa - corps * GRADE_LABEL_MARGIN
            val largeurChiffre = text.measureText(chiffre)
            val reduction = if (largeurChiffre > largeurUtile && largeurChiffre > 0f) largeurUtile / largeurChiffre else 1f
            val corpsCase = max(corps * reduction, min(corps, Lisibilite.corpsPourCapitale()))
            text.textSize = corpsCase
            text.color = climbInk(troncon.pente)
            val ligneCase = if (corpsCase == corps) ligne else (haut + bas) / 2f - (text.descent() + text.ascent()) / 2f
            canvas.drawText(chiffre, (xa + xb) / 2f, ligneCase, text)
            text.textSize = corps
        }
        canvas.restore()
    }

    /** La bande jaune pâle de la portion détaillée, du haut du profil à son pied. */
    private fun drawDetailBand(
        canvas: Canvas,
        window: ProfileWindow,
        detail: ClosedFloatingPointRange<Double>,
        scale: FisheyeScale,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        fun x(distance: Double) =
            (left + scale.fractionAt(distance - window.start) * (right - left)).toFloat().coerceIn(left, right)
        canvas.drawRect(x(detail.start), top, x(detail.endInclusive), bottom, Paint().apply { color = DETAIL_BAND })
    }

    /**
     * Le détour d'un reroutage : la portion de trace contournée est effacée — son relief est
     * celui d'une route qu'on ne roule pas —, et remplacée par un trait rouge en pointillés, à
     * plat, à l'altitude où la trace reprend. Le Karoo donne le tracé du chemin rouge et non
     * son relief : le dessiner plat dit « inconnu », là où recopier la trace mentait.
     */
    private fun drawRejointe(
        canvas: Canvas,
        model: ProfileFieldModel,
        rejointe: Rejointe,
        scale: FisheyeScale,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        labelSize: Float,
    ) {
        val window = model.window
        val span = window.elevationSpan.takeIf { it > 0 } ?: return
        fun x(d: Double) = (left + scale.fractionAt(d - window.start) * (right - left)).toFloat().coerceIn(left, right)
        val xa = x(max(rejointe.debut, window.start))
        val xb = x(min(rejointe.fin, window.end))
        if (xb - xa < 2f) return
        val reprise = interpolate(window.points, rejointe.fin)
        val y = (bottom - ((reprise - window.minElevation) / span * (bottom - top)).toFloat()).coerceIn(top, bottom - 1f)

        canvas.drawRect(xa, top - CREST_WIDTH, xb, bottom + 1f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        canvas.drawLine(xa, y, xb, y, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FieldPalette.REJOIN
            strokeWidth = CREST_WIDTH
            style = Paint.Style.STROKE
            pathEffect = DashPathEffect(floatArrayOf(10f, 7f), 0f)
        })
        val texte = model.rejointeLabel ?: return
        val pinceau = Lisibilite.pinceau(max(labelSize * 0.8f, Lisibilite.corpsPourCapitale()), FieldPalette.REJOIN)
            .apply { textAlign = Paint.Align.CENTER }
        if (pinceau.measureText(texte) > xb - xa) return
        canvas.drawText(texte, (xa + xb) / 2f, y - labelSize * 0.5f, pinceau)
    }

    private fun crestPaint(color: Int, width: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = width
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        this.color = color
    }

    /**
     * Les graduations, dont l'espacement inégal est la seule chose qui trahisse la
     * compression.
     *
     * Sans elles l'œil suppose une échelle régulière et lit un faux relief : une bosse à
     * trente kilomètres lui paraît deux fois plus courte qu'une bosse à trois. Elles ne sont
     * donc pas un ornement, et c'est pourquoi leurs traits subsistent même quand le champ est
     * trop court pour porter les chiffres — un espacement irrégulier se voit sans se lire.
     */
    private fun drawAxis(
        canvas: Canvas,
        model: ProfileFieldModel,
        scale: FisheyeScale,
        left: Float,
        right: Float,
        bottom: Float,
        tickSize: Float,
        labelled: Boolean,
        palette: Palette,
    ) {
        val usable = right - left
        val gap = if (labelled) {
            (tickSize * TICK_LABEL_WIDTHS / usable).coerceIn(MIN_GAP, MAX_GAP)
        } else {
            MIN_GAP
        }
        val unitMeters = Format.longDistanceUnitMeters(model.units)
        val unit = Format.longDistanceUnit(model.units)
        // Graisse moyenne : à corps égal, des chiffres maigres en bleu pâle par-dessus une
        // silhouette colorée se lisent nettement moins bien qu'en medium, pour le même
        // encombrement. C'est la fonte que le Karoo emploie lui-même pour ses libellés.
        val text = Lisibilite.pinceau(tickSize, palette.textSecondary).apply {
            textAlign = Paint.Align.CENTER
        }
        val baseline = bottom + TICK_LENGTH + tickSize

        // Sous l'échelle comprimée, les graduations comptent depuis le coureur et leur
        // espacement inégal est ce qui trahit la compression. À échelle régulière, elles
        // portent le compteur du parcours — « 26, 28, 30 » — comme sur le profil natif : la
        // marque de position s'y lit alors comme un point sur cette règle, et la portée n'a
        // plus à s'écrire, elle se lit sur les kilomètres.
        val graduations: List<Pair<Float, String>> = if (model.compressed) {
            val ticks = scale.ticks(minimumGap = gap.toDouble(), unit = unitMeters)
            ticks.mapIndexed { index, tick ->
                (left + (tick.fraction * usable).toFloat()) to Format.axisValue(tick.value) + unitSuffix(index, ticks.lastIndex, unit)
            }
        } else {
            // Les kilomètres du parcours tiennent en deux ou trois chiffres : l'écart exigé
            // se mesure sur eux, et non sur les libellés à décimale de l'échelle comprimée,
            // sans quoi l'axe sautait de 2 en 5 pour rien.
            val ecart = (tickSize * ABSOLUTE_TICK_LABEL_WIDTHS / usable).coerceIn(MIN_GAP, MAX_GAP)
            // Sans unité : les kilomètres du parcours se reconnaissent, comme sur le profil
            // natif, et « 14 km » sortait du cadre là où « 14 » y tient.
            absoluteTicks(model, left, usable, if (labelled) ecart else MIN_GAP, unitMeters)
        }
        if (graduations.isEmpty()) return

        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            strokeWidth = 2f
        }
        graduations.forEach { (x, caption) ->
            canvas.drawLine(x, bottom, x, bottom + TICK_LENGTH, rule)
            if (!labelled || caption.isEmpty()) return@forEach
            // Un chiffre qui sortirait du cadre à droite ne s'écrit pas ; son trait reste.
            if (x + text.measureText(caption) / 2f > right) return@forEach
            canvas.drawText(caption, x, baseline, text)
        }
    }

    /**
     * L'unité une seule fois, sur le dernier repère : la répéter à chaque graduation
     * remplirait l'axe du mot le moins informatif qu'il porte.
     */
    private fun unitSuffix(index: Int, last: Int, unit: String): String =
        if (index == last) " $unit" else ""

    /**
     * Les graduations d'une fenêtre à échelle régulière : les multiples ronds de l'unité
     * — tous les 1, 2 ou 5 kilomètres selon la place — comptés depuis le départ du parcours.
     */
    private fun absoluteTicks(
        model: ProfileFieldModel,
        left: Float,
        usable: Float,
        gap: Float,
        unitMeters: Double,
    ): List<Pair<Float, String>> {
        val window = model.window
        val span = window.distanceSpan.takeIf { it > 0.0 } ?: return emptyList()
        val step = ABSOLUTE_LADDER.firstOrNull { it * unitMeters / span >= gap } ?: return emptyList()
        val decalage = model.decalageCompteur
        return absoluteLabels((window.start + decalage) / unitMeters, (window.end + decalage) / unitMeters, step).map { (valeur, texte) ->
            left + ((valeur * unitMeters - decalage - window.start) / span * usable).toFloat() to texte
        }
    }

    /**
     * Les graduations de [start] à [end], comptées dans l'unité du coureur, et leur chiffre.
     *
     * Au pas d'un demi, seuls les entiers s'écrivent ; les demis gardent leur trait, comme
     * sur une règle. Les écrire arrondis à l'unité donnait « 38, 38, 39, 39 » à l'approche
     * de l'arrivée, là où la fenêtre raccourcit — et les écrire avec leur décimale ne tient
     * pas dans l'écart prévu pour deux chiffres. Quand la fenêtre est trop courte pour porter
     * deux entiers, les demis prennent leur décimale : un seul repère ne situe rien.
     */
    internal fun absoluteLabels(start: Double, end: Double, step: Double): List<Pair<Double, String>> {
        val premier = ceil(start / step).toLong()
        val dernier = floor(end / step).toLong()
        val valeurs = (premier..dernier).map { it * step }
        val entier = { v: Double -> abs(v - Math.rint(v)) < 1e-9 }
        if (step >= 1.0 || valeurs.count(entier) >= 2) {
            return valeurs.map { v -> v to if (entier(v)) Format.axisValue(v) else "" }
        }
        return valeurs.map { v -> v to String.format(Locale.getDefault(), "%.1f", v) }
    }

    private fun drawClimbMarkers(
        canvas: Canvas,
        model: ProfileFieldModel,
        scale: FisheyeScale,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        labelSize: Float,
        palette: Palette,
    ) {
        val window = model.window
        fun x(distance: Double) =
            left + (scale.fractionAt(distance - window.start) * (right - left)).toFloat()

        val overlay = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textPrimary
            textSize = labelSize * 0.9f
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }

        // La pente moyenne est écrite sur les trois prochaines côtes, même étroites : ce sont
        // celles qu'on prépare, et l'échelle comprimée les rétrécit précisément à mesure
        // qu'elles s'éloignent — la troisième n'aurait jamais eu son chiffre. Au-delà, seules
        // les côtes assez larges le portent : à dix kilomètres, un pourcentage n'est plus une
        // information mais un encombrement.
        var precedentDroite = Float.NEGATIVE_INFINITY
        // Une côte passée ne se marque plus : son chiffre annonçait ce qui arrivait, et
        // derrière le coureur il ne dirait plus que ce qui est fait — la crête blanche le
        // montre déjà. Celle qu'on est en train de monter garde le sien, jusqu'au sommet.
        val devant = model.positionDistance ?: window.start
        model.climbs
            .filter { it.endDistance > devant && it.startDistance < window.end }
            .forEachIndexed { rang, climb ->
                val startX = x(max(climb.startDistance, window.start))
                val endX = x(min(climb.endDistance, window.end))
                if (endX - startX < 6f) return@forEachIndexed

                // Un voile clair, sans teinte de pente : il dit l'étendue de la côte, et
                // c'est le chiffre au-dessus qui dit sa pente.
                overlay.color = FieldPalette.translucent(palette.textPrimary, CLIMB_OVERLAY_ALPHA)
                canvas.drawRect(startX, top, endX, bottom, overlay)

                val etiquette = "${climb.grade.toInt()}%"
                val demi = text.measureText(etiquette) / 2f
                // Toujours au centre de la côte, et il défile avec elle. Il s'est écarté un
                // temps du trait de position pour ne pas passer dessous, mais l'écart le
                // faisait sauter sur la fin de la côte, où il annonçait une rampe qui n'arrive
                // pas. Il passe donc sous l'étiquette de position, qui le couvre le temps du
                // passage : c'est ce qui a été demandé.
                val centre = ((startX + endX) / 2).coerceIn(left + demi, right - demi)
                // Deux chiffres qui se chevauchent n'en font qu'un illisible : le second cède.
                if ((rang < COTES_ETIQUETEES || endX - startX > labelSize * 2.4f) &&
                    centre - demi > precedentDroite
                ) {
                    canvas.drawText(etiquette, centre, top + labelSize, text)
                    precedentDroite = centre + demi + labelSize * 0.3f
                }
            }
    }

    /**
     * Les points d'intérêt à venir, jalonnés sur la bande.
     *
     * La marque est un **triangle pointe en bas**, et non un disque, pour la raison même que
     * le rendu de la carte donne à son repère : une pointe désigne un endroit précis, là où un
     * disque ne fait que le couvrir. À cette échelle, un point d'intérêt occupe une distance
     * nulle et l'œil doit pouvoir lire laquelle sans arbitrer entre deux bords.
     *
     * La marque seule flotterait : c'est le trait qui la rattache à la bande, en descendant de
     * sa pointe jusqu'à la base. Il est **pointillé** là où le repère de position est plein —
     * deux verticales qui ne disent pas la même chose ne peuvent pas se ressembler, et la
     * forme les sépare mieux que la teinte à trois pixels de large.
     *
     * Le magenta est celui des pastilles de la carte, pris au même endroit : c'est ce qui
     * permet de reconnaître la même chose d'un champ à l'autre.
     *
     * L'écart minimal n'est pas cosmétique. L'échelle comprime le lointain au point que
     * plusieurs points d'intérêt de la fin y tombent dans la même colonne : sans lui, ils se
     * superposeraient en une tache dont on ne saurait ni combien ils sont, ni où.
     *
     * Il se mesure sur l'**épaisseur du trait**, jamais sur la demi-largeur de la marque.
     * Celle-ci dit la taille du dessin, pas la résolution de la lecture : indexé sur elle,
     * grossir la marque faisait disparaître des points bien distincts — deux ravitaillements
     * séparés de 1,4 km s'effaçaient l'un l'autre dans le champ plein. Deux marques qui se
     * touchent restent deux ; deux marques au même endroit n'en font qu'une.
     */
    private fun drawPoiMarkers(
        canvas: Canvas,
        model: ProfileFieldModel,
        scale: FisheyeScale,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
    ) {
        if (model.pois.isEmpty()) return
        val window = model.window
        val demiLargeur = ((bottom - top) * POI_MARK_FRACTION).coerceIn(6f, 11f)
        // Le trait reste mince quand la marque grossit : c'est une tige, pas une barre, et
        // c'est la tête qu'on doit voir. Les tirets suivent l'épaisseur plutôt que la
        // demi-largeur, sans quoi une grosse marque les espaçait au point de n'en laisser deux.
        val epaisseur = max(2f, demiLargeur * 0.34f)
        val trait = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FieldPalette.POI
            style = Paint.Style.STROKE
            strokeWidth = epaisseur
            pathEffect = DashPathEffect(floatArrayOf(epaisseur * 1.8f, epaisseur * 1.8f), 0f)
        }
        val marque = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = FieldPalette.POI
            style = Paint.Style.FILL
        }
        val cy = top + demiLargeur + 1f
        val ecartMini = max(4f, epaisseur * 1.6f)
        val triangle = Path()
        var precedent = Float.NEGATIVE_INFINITY

        model.pois
            // Devant le coureur seulement : la fenêtre commence derrière lui, et un point
            // déjà passé n'est plus un jalon, c'est un souvenir.
            .filter { it.distanceAlongRoute >= (model.positionDistance ?: window.start) && it.distanceAlongRoute <= window.end }
            .sortedBy { it.distanceAlongRoute }
            .forEach { poi ->
                val fraction = scale.fractionAt(poi.distanceAlongRoute - window.start)
                val x = left + (fraction * (right - left)).toFloat()
                if (x - precedent < ecartMini) return@forEach
                precedent = x
                val pointe = cy + demiLargeur * POI_TIP_RATIO
                canvas.drawLine(x, pointe, x, bottom, trait)
                triangle.rewind()
                triangle.moveTo(x - demiLargeur, cy - demiLargeur)
                triangle.lineTo(x + demiLargeur, cy - demiLargeur)
                triangle.lineTo(x, pointe)
                triangle.close()
                canvas.drawPath(triangle, marque)
            }
    }

    /**
     * Le trait de position : vertical, du jaune de la crête, sur toute la hauteur.
     *
     * Il a été bleu, avec un triangle sous l'axe. Le Karoo le fait jaune et nu, et c'est la
     * silhouette qui change de teinte à son passage — blanc derrière, jaune devant — qui le
     * rend lisible, non sa propre couleur.
     */
    private fun drawPositionMarker(canvas: Canvas, x: Float, top: Float, bottom: Float) {
        canvas.drawLine(x, top, x, bottom, crestPaint(CREST, MARKER_WIDTH))
    }

    private fun drawLabels(
        canvas: Canvas,
        model: ProfileFieldModel,
        left: Float,
        right: Float,
        baseline: Float,
        labelSize: Float,
        palette: Palette,
    ): Float {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // En blanc dans une côte : distance, dénivelé et rang y sont ce qu'on vient lire,
            // et non des légendes du profil.
            color = if (model.climbZoom != null) palette.textPrimary else palette.textSecondary
            textSize = labelSize
            typeface = Typeface.DEFAULT_BOLD
        }
        model.ascentLabel?.let {
            paint.textAlign = Paint.Align.LEFT
            canvas.drawText(it, left, baseline - labelSize * 0.2f, paint)
        }
        model.rangeLabel?.let {
            paint.textAlign = Paint.Align.RIGHT
            canvas.drawText(it, right, baseline - labelSize * 0.2f, paint)
        }
        // Où finit le libellé de gauche, pour que les cartouches du coin ne le couvrent pas.
        return left + (model.ascentLabel?.let { paint.measureText(it) } ?: 0f)
    }

    private fun drawEmpty(canvas: Canvas, area: RectF, message: String?, palette: Palette) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.textSecondary
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
            textSize = (area.height() * 0.22f).coerceIn(10f, 26f)
        }
        val centerY = area.centerY() - (paint.descent() + paint.ascent()) / 2f
        // Le message est ramené à la largeur du champ. Ces phrases-là sont longues — elles
        // expliquent une absence — et débordaient d'un champ étroit, où elles se lisaient
        // tronquées sans que rien ne le signale. Mieux vaut l'écrire plus petit que le couper.
        val text = message ?: "—"
        val place = area.width() * 0.92f
        val mesure = paint.measureText(text)
        if (mesure > place && place > 0f) paint.textSize *= place / mesure
        canvas.drawText(text, area.centerX(), centerY, paint)
    }

    /** Le point le plus haut entre deux distances, bornes comprises. */
    private fun crest(points: List<ProfilePoint>, from: Double, to: Double): Double {
        if (points.isEmpty()) return 0.0
        var top = max(interpolate(points, from), interpolate(points, to))
        var index = upperBound(points, from)
        while (index < points.size && points[index].distance < to) {
            top = max(top, points[index].elevation)
            index++
        }
        return top
    }

    /** Altitude interpolée, les distances hors bornes étant ramenées aux extrémités. */
    private fun interpolate(points: List<ProfilePoint>, distance: Double): Double {
        if (points.isEmpty()) return 0.0
        if (distance <= points.first().distance) return points.first().elevation
        if (distance >= points.last().distance) return points.last().elevation
        val index = upperBound(points, distance).coerceIn(1, points.size - 1)
        val before = points[index - 1]
        val after = points[index]
        val span = after.distance - before.distance
        if (span <= 0.0) return after.elevation
        return before.elevation + (distance - before.distance) / span * (after.elevation - before.elevation)
    }

    private fun upperBound(points: List<ProfilePoint>, distance: Double): Int {
        var low = 0
        var high = points.size
        while (low < high) {
            val mid = (low + high) ushr 1
            if (points[mid].distance < distance) low = mid + 1 else high = mid
        }
        return low
    }

    /**
     * Demi-largeur de la marque d'un point d'intérêt, en part de la hauteur de la bande.
     *
     * Relevé sur l'appareil : à 5,5 %, la marque faisait 2,8 px de demi-largeur dans le
     * bandeau du tableau de bord, soit **0,37 mm** sur l'écran du Karoo 3 — invisible en
     * roulant. Elle vaut désormais 7,2 px là, et 11 px dans le champ plein.
     */
    private const val POI_MARK_FRACTION = 0.14f

    /**
     * Longueur de la pointe du triangle, en part de sa demi-largeur.
     *
     * Au-delà de 1, le triangle descend plus bas que ne l'aurait fait un disque de même
     * largeur : c'est voulu. Un triangle inscrit dans le cercle ne couvre que quatre dixièmes
     * de sa surface et paraîtrait avoir rapetissé, alors qu'on vient de le grossir.
     */
    private const val POI_TIP_RATIO = 1.2f

    /**
     * Le jaune de l'itinéraire du Karoo, franc sur la crête et le trait de position, voilé
     * sous la crête. Le voile laisse le fond de l'écran assombrir l'aplat, comme sur le
     * profil natif où il tire vers l'ocre.
     */
    internal const val CREST = KarooColors.LEMON_YELLOW
    internal const val FILL = 0xA6F2D600.toInt()
    private const val CREST_WIDTH = 3f

    /** Le trait de position, un peu plus épais que la crête qu'il croise. */
    private const val MARKER_WIDTH = 4f

    /** La crête de ce qui est fait, en blanc et un peu plus fine : elle n'est plus l'enjeu. */
    private const val BEHIND_WIDTH = 2.5f

    /** Opacité du voile qui marque l'étendue d'une côte. */
    private const val CLIMB_OVERLAY_ALPHA = 36

    /**
     * La longueur d'un tronçon de pente sous le zoom de côte (m), celle du ClimbPro du Karoo.
     */
    internal const val GRADE_SEGMENT_METERS = 100.0

    /** Blanc exigé de part et d'autre d'un pourcentage sous son tronçon, en corps. */
    private const val GRADE_LABEL_MARGIN = 0.1f

    /** La part de la largeur d'un tronçon qu'un « 10 » peut occuper. */
    private const val GRADE_LABEL_FILL = 0.88f

    /** Les hachures de la part montée : épaisseur du trait et pas entre deux traits (px). */
    private const val HATCH_WIDTH = 3f
    private const val HATCH_STEP = 9f

    /** Le voile gris de la part parcourue, dans la planche. */
    private const val FAIT_GRIS = 0x4DFFFFFF

    /**
     * Les cases de pente : hauteur en corps de graduation, blanc au-dessus, bordure, encre —
     * celle du Climber, un noir bleuté.
     */
    private const val GRADE_TILE_HEIGHT = 1.9f
    private const val GRADE_TILE_GAP = 3f
    private const val GRADE_TILE_BORDER = 2f
    private const val GRADE_TILE_INK = 0xFF06141A.toInt()

    /** Les tronçons du profil de côte entière (m), et leur nombre maximal. */
    internal val PROFILE_GRADE_STEPS = listOf(100.0, 200.0, 250.0, 500.0, 1_000.0)
    internal const val MAX_PROFILE_SEGMENTS = 16

    /**
     * La bande de la portion détaillée : un gris clair voilé. Elle a été jaune pâle, et se
     * confondait en roulant avec le trait de position et le jaune de pente : un repère
     * d'échelle ne doit pas porter une couleur qui a déjà un sens sur le bandeau.
     */
    internal const val DETAIL_BAND = 0x59D8DCE0


    /**
     * L'étiquette de position : l'encre sombre du nombre, son corps en part de celui des
     * libellés, le blanc de part et d'autre et l'arrondi des coins, en part de la hauteur.
     */
    private const val POSITION_LABEL_INK = 0xFF11181C.toInt()
    private const val POSITION_LABEL_RATIO = 0.9f
    private const val POSITION_LABEL_PADDING = 0.3f
    private const val POSITION_LABEL_CORNER = 0.25f

    /**
     * L'étiquette de position, un cinquième plus grosse que les libellés du profil.
     *
     * C'est le compteur du coureur, le chiffre qu'il cherche en regardant le bandeau ; à la
     * taille des libellés, il fallait s'y reprendre à deux fois après une sortie.
     */
    private const val POSITION_LABEL_SCALE = 1.2f

    /** L'écart entre l'en-tête et le haut du tracé quand le rapport est écrit, en corps de libellé. */
    private const val ECART_SOUS_RAPPORT = 0.75f

    /** L'écart entre deux cartouches voisins, en hauteur de cartouche. */
    private const val ECART_CARTOUCHES = 0.25f

    /** Le même écart pour les marques des points d'intérêt, qui restent plus près de l'en-tête. */
    private const val ECART_POI_SOUS_RAPPORT = 0.35f

    /** Le corps du titre de côte du tableau de guidage, en px pour [LARGEUR_REF] de large. */
    private const val ENTETE_RAPPORT = 34f
    private const val LARGEUR_REF = 478f

    /** La part de la hauteur du champ que l'en-tête agrandi ne dépasse pas. */
    private const val ENTETE_RAPPORT_PART_MAX = 0.24f

    /** Les pas possibles des graduations à échelle régulière, dans l'unité du coureur. */
    private val ABSOLUTE_LADDER = listOf(0.5, 1.0, 2.0, 5.0, 10.0, 20.0, 50.0)

    /** Longueur du trait d'une graduation sous l'axe. */
    /** Nombre de côtes portant leur pente moyenne quelle que soit leur largeur à l'écran. */
    private const val COTES_ETIQUETEES = 3

    private const val TICK_LENGTH = 4f

    /**
     * Corps des graduations, en part de celui des libellés du haut.
     *
     * Elles ne sont pas une mention légale : c'est **par elles** que la compression de
     * l'échelle se lit. Un œil qui suppose une échelle régulière lit un faux relief, et
     * l'espacement inégal des chiffres est la seule chose qui le détrompe. À 72 % elles
     * étaient au bord du lisible en roulant, et 88 % ne suffisait toujours pas.
     *
     * À parité, elles atteignent le corps des libellés du haut — c'est le plafond de ce
     * réglage-ci, et il est volontaire : au-delà, l'axe pèserait plus que la distance et le
     * dénivelé qu'il sert à situer. Les grossir encore demanderait de desserrer le plafond
     * des libellés, pas ce rapport.
     */
    private const val TICK_TEXT_RATIO = 1.0f
    /** Hauteurs de libellé qu'il faut à la bande pour porter aussi les en-têtes. */
    private const val ENTETE_HEIGHTS = 4.2f

    /**
     * Le champ ne porte les chiffres de l'axe qu'à partir de cette hauteur, en corps.
     *
     * Desserré chaque fois que les chiffres grossissent : le seuil se compte en multiples du
     * corps, si bien qu'agrandir la police relève le seuil et peut faire disparaître les
     * chiffres là où on voulait mieux les voir. Le bandeau bas du tableau de bord (102 px)
     * est le cas court qui décide : à 6,2 il tombait à 0,8 px du seuil, une marge qu'un
     * simple changement de gabarit efface sans prévenir. Les traits, eux, subsistent toujours.
     */
    private const val LABELLED_AXIS_HEIGHTS = 5.6f

    /** Largeur réservée à une étiquette de graduation, en corps. */
    private const val TICK_LABEL_WIDTHS = 3.4f

    /** La même réserve pour les kilomètres du parcours, plus courts. */
    private const val ABSOLUTE_TICK_LABEL_WIDTHS = 2.2f

    private const val MIN_GAP = 0.08f
    private const val MAX_GAP = 0.34f
}
