package io.github.jmallus.guidage.extension

import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.RideProfile
import kotlin.math.roundToInt

/**
 * Le profil de montée réparti sur deux champs empilés, pour qu'il gagne en hauteur.
 *
 * Le Karoo impose la taille de chaque emplacement, et aucun ne donne au profil plus que sa
 * part de la page. Deux champs pleine largeur posés l'un sous l'autre dessinent donc chacun
 * le **même** profil sur un canevas fictif couvrant les deux emplacements et l'écart qui les
 * sépare, et n'en gardent que leur part : le haut, ou le bas. Posés côte à côte dans le bon
 * ordre, ils se lisent comme un seul champ.
 */
enum class MoitieProfil(val typeId: String) {
    HAUT("montee-haut"),
    BAS("montee-bas");

    val autre: MoitieProfil get() = if (this == HAUT) BAS else HAUT
}

object ProfilScinde {

    /**
     * L'écart, en pixels, entre le bas d'un champ et le haut du champ posé dessous.
     *
     * Relevé sur une photo du Karoo 3 : la couture y mesure un pixel et une fraction. Le Karoo
     * peint cette bande lui-même ; la courbe qui y passe est perdue. L'écart doit donc rester
     * plus mince que la crête : à quatre pixels, valeur d'abord supposée, une crête presque
     * plate s'effaçait en traversant la couture.
     */
    const val ECART_PX = 1

    /** Le canevas fictif commun aux deux moitiés, et la place qu'y prend celle-ci. */
    data class Cadre(val hauteurTotale: Int, val decalage: Int)

    /**
     * @param hauteur la hauteur en pixels de ce champ, celle que le Karoo lui accorde.
     * @param rangs sa hauteur sur la grille de 60, pour convertir celle de l'autre moitié.
     * @param rangsAutre la hauteur de l'autre moitié sur la grille, ou null si elle n'est pas
     *   sur la page — on la suppose alors de la même taille, ce qui est le cas courant de deux
     *   emplacements jumeaux, et donne au moins un champ cohérent dans l'éditeur.
     */
    fun cadre(moitie: MoitieProfil, hauteur: Int, rangs: Int, rangsAutre: Int?, ecart: Int = ECART_PX): Cadre {
        val hauteurAutre = if (rangsAutre != null && rangsAutre > 0 && rangs > 0) {
            (hauteur.toDouble() * rangsAutre / rangs).roundToInt()
        } else {
            hauteur
        }
        val total = hauteur + ecart + hauteurAutre
        return when (moitie) {
            MoitieProfil.HAUT -> Cadre(total, 0)
            MoitieProfil.BAS -> Cadre(total, hauteurAutre + ecart)
        }
    }

    /**
     * La hauteur sur la grille de l'autre moitié, lue sur la page en cours, ou null si elle
     * n'y est pas.
     *
     * karoo-ext ne donne pas la position des champs, seulement leur liste et leur taille : on ne
     * peut donc pas vérifier que les deux moitiés sont réellement l'une sous l'autre. C'est au
     * coureur de les poser ainsi.
     */
    fun rangsAutre(page: RideProfile.Page?, moitie: MoitieProfil, extension: String): Int? {
        val id = DataType.dataTypeId(extension, moitie.autre.typeId)
        return page?.elements?.firstOrNull { it.dataTypeId == id }?.gridSize?.second
    }
}
