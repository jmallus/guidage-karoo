package io.github.jmallus.guidage.core

/**
 * Ce qu'une côte annoncée par le Karoo donne, confrontée au profil qu'il nous envoie.
 *
 * @property debut pied annoncé, depuis le départ (m)
 * @property longueur longueur annoncée (m)
 * @property penteAnnoncee pente moyenne annoncée (%)
 * @property penteProfil pente que le profil donne entre le pied et le sommet annoncés (%)
 * @property calage décalage (m) qui place sur le profil la plus forte montée de cette longueur,
 *   à moins de [ReleveEchelle.CALAGE_MAX_METERS] du pied annoncé ; positif quand elle est plus loin
 * @property penteCalee pente du profil une fois la côte décalée de [calage] (%)
 */
data class ReleveCote(
    val debut: Double,
    val longueur: Double,
    val penteAnnoncee: Double,
    val penteProfil: Double,
    val calage: Double,
    val penteCalee: Double,
)

/**
 * Les longueurs d'un itinéraire, telles que chaque source les donne, et ses côtes.
 *
 * @property longueurAnnoncee la longueur que le Karoo annonce (`routeDistance`), échelle de notre abscisse
 * @property longueurTrace la longueur du tracé décodé
 * @property longueurProfil la dernière distance du profil d'altitude, échelle des côtes du Karoo
 * @property cotesGardees le nombre de côtes que le bandeau garde après confrontation au profil
 */
data class Releve(
    val longueurAnnoncee: Double,
    val longueurTrace: Double,
    val longueurProfil: Double?,
    val cotes: List<ReleveCote>,
    val cotesGardees: Int,
)

/**
 * Le relevé qui doit dire si notre abscisse, le profil et les côtes du Karoo parlent la même
 * échelle.
 *
 * Une sortie a montré nos cases de pente négatives et notre silhouette en descente là où le
 * ClimbPro du Karoo annonçait 5 % — sur le même profil, puisque l'un et l'autre le tiennent
 * du Karoo. L'écart n'est donc pas dans le calcul de la pente mais dans l'endroit où on la
 * lit. Le code ne dit pas lequel des deux se décale : il faut les chiffres d'un vrai
 * itinéraire. Ce relevé les met sur l'écran de réglages, sans câble ni `adb`, comme le carnet
 * des champs le fait pour leurs dimensions.
 *
 * Le calage d'une côte est l'indice le plus parlant : si le profil porte la montée annoncée
 * quelques centaines de mètres plus loin, et d'autant plus loin qu'on avance dans
 * l'itinéraire, les deux échelles diffèrent.
 */
object ReleveEchelle {

    /** Portée de la recherche du calage, de part et d'autre du pied annoncé (m). */
    const val CALAGE_MAX_METERS = 3_000.0

    private const val PAS_CALAGE_METERS = 10.0

    fun releve(route: Route): Releve {
        val profil = route.profile?.takeIf { !it.isEmpty }
        return Releve(
            longueurAnnoncee = route.totalDistance,
            longueurTrace = Geo.length(route.path),
            longueurProfil = profil?.totalDistance,
            cotes = if (profil == null) emptyList() else route.climbsKaroo.map { cote(profil, it) },
            cotesGardees = route.climbs.size,
        )
    }

    fun cote(profil: ElevationProfile, cote: RouteClimb): ReleveCote {
        val longueur = cote.length.coerceAtLeast(1.0)
        fun montee(decalage: Double): Double {
            val debut = cote.startDistance + decalage
            return (profil.elevationAt(debut + longueur) ?: 0.0) - (profil.elevationAt(debut) ?: 0.0)
        }
        // La plus forte montée nette de cette longueur, la plus proche du pied annoncé à égalité :
        // c'est là que le ClimbPro, qui découpe ses côtes sur ce profil, l'aurait posée.
        var calage = 0.0
        var meilleure = montee(0.0)
        val pas = (CALAGE_MAX_METERS / PAS_CALAGE_METERS).toInt()
        for (i in 1..pas) {
            for (decalage in doubleArrayOf(i * PAS_CALAGE_METERS, -i * PAS_CALAGE_METERS)) {
                if (cote.startDistance + decalage < 0.0) continue
                val m = montee(decalage)
                if (m > meilleure + 0.05) {
                    meilleure = m
                    calage = decalage
                }
            }
        }
        return ReleveCote(
            debut = cote.startDistance,
            longueur = cote.length,
            penteAnnoncee = cote.grade,
            penteProfil = montee(0.0) / longueur * 100.0,
            calage = calage,
            penteCalee = meilleure / longueur * 100.0,
        )
    }
}
