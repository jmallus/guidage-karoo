package io.github.jmallus.guidage.extension

import io.hammerhead.karooext.models.DataType
import io.hammerhead.karooext.models.RideProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProfilScindeTest {

    @Test
    fun `deux moities jumelles partagent le meme canevas, l'ecart entre elles`() {
        val haut = ProfilScinde.cadre(MoitieProfil.HAUT, hauteur = 160, rangs = 15, rangsAutre = 15, ecart = 4)
        val bas = ProfilScinde.cadre(MoitieProfil.BAS, hauteur = 160, rangs = 15, rangsAutre = 15, ecart = 4)
        assertEquals(324, haut.hauteurTotale)
        assertEquals(haut.hauteurTotale, bas.hauteurTotale)
        assertEquals(0, haut.decalage)
        assertEquals(164, bas.decalage)
    }

    @Test
    fun `des moities inegales se raccordent quand meme`() {
        // Le haut sur 18 rangs, le bas sur 24 : chacun doit retrouver le même canevas, sans
        // quoi la courbe ferait une marche à la couture.
        val haut = ProfilScinde.cadre(MoitieProfil.HAUT, hauteur = 192, rangs = 18, rangsAutre = 24, ecart = 4)
        val bas = ProfilScinde.cadre(MoitieProfil.BAS, hauteur = 256, rangs = 24, rangsAutre = 18, ecart = 4)
        assertEquals(haut.hauteurTotale, bas.hauteurTotale)
        assertEquals(192 + 4, bas.decalage)
    }

    @Test
    fun `sans l'autre moitie sur la page, on la suppose de la meme taille`() {
        val bas = ProfilScinde.cadre(MoitieProfil.BAS, hauteur = 160, rangs = 15, rangsAutre = null, ecart = 4)
        assertEquals(324, bas.hauteurTotale)
        assertEquals(164, bas.decalage)
    }

    @Test
    fun `la hauteur de l'autre moitie se lit sur la page en cours`() {
        val page = RideProfile.Page(
            false,
            listOf(
                RideProfile.Page.Element(DataType.dataTypeId("guidage", "edge-compact"), 60 to 18),
                RideProfile.Page.Element(DataType.dataTypeId("guidage", "montee-haut"), 60 to 20),
                RideProfile.Page.Element(DataType.dataTypeId("guidage", "montee-bas"), 60 to 22),
            ),
        )
        assertEquals(22, ProfilScinde.rangsAutre(page, MoitieProfil.HAUT, "guidage"))
        assertEquals(20, ProfilScinde.rangsAutre(page, MoitieProfil.BAS, "guidage"))
        assertNull(ProfilScinde.rangsAutre(null, MoitieProfil.HAUT, "guidage"))
    }
}
