package io.github.marlboro62.obd2ha.core

/** Marque d'une voiture : reconnue dans son nom, ou choisie dans sa fiche. [id] est aussi le nom du logo. */
enum class Brand(val id: String, val label: String, words: String = "") {
    ACURA("acura", "Acura"), ALFA("alfaromeo", "Alfa Romeo", "alfa|giulia|giulietta|stelvio"), ASTON("astonmartin", "Aston Martin", "aston"),
    AUDI("audi", "Audi"), BENTLEY("bentley", "Bentley"), BMW("bmw", "BMW"), BUGATTI("bugatti", "Bugatti"), CADILLAC("cadillac", "Cadillac"),
    CHEVROLET("chevrolet", "Chevrolet"), CHRYSLER("chrysler", "Chrysler"), CITROEN("citroen", "Citroën", "berlingo|picasso"),
    DACIA("dacia", "Dacia", "duster|sandero|logan|jogger"), DS("dsautomobiles", "DS", "ds3|ds4|ds5|ds7"), FERRARI("ferrari", "Ferrari"), FIAT("fiat", "Fiat"),
    FORD("ford", "Ford", "fiesta|mondeo|kuga|mustang"), HONDA("honda", "Honda"), HYUNDAI("hyundai", "Hyundai"), INFINITI("infiniti", "Infiniti"),
    IVECO("iveco", "Iveco"), JAGUAR("jaguar", "Jaguar"), JEEP("jeep", "Jeep"), KIA("kia", "Kia"), LADA("lada", "Lada"),
    LAMBORGHINI("lamborghini", "Lamborghini"), LAND("landrover", "Land Rover", "range rover|defender"), MASERATI("maserati", "Maserati"), MAZDA("mazda", "Mazda"),
    MCLAREN("mclaren", "McLaren"), MERCEDES("mercedes", "Mercedes", "benz|slk|amg|sprinter|vito"), MG("mg", "MG"), MINI("mini", "Mini"),
    MITSUBISHI("mitsubishi", "Mitsubishi"), NISSAN("nissan", "Nissan", "qashqai|juke|micra"), OPEL("opel", "Opel", "corsa|astra|zafira|insignia"),
    PEUGEOT("peugeot", "Peugeot"), POLESTAR("polestar", "Polestar"), PORSCHE("porsche", "Porsche"), RAM("ram", "Ram"),
    RENAULT("renault", "Renault", "laguna|clio|megane|scenic|twingo|captur|kangoo|espace|trafic|zoe|kadjar|austral"), ROLLS("rollsroyce", "Rolls-Royce", "rolls"),
    SEAT("seat", "Seat", "ibiza|leon"), SKODA("skoda", "Škoda", "octavia|fabia"), SMART("smart", "Smart"), SUBARU("subaru", "Subaru"), SUZUKI("suzuki", "Suzuki"),
    TESLA("tesla", "Tesla"), TOYOTA("toyota", "Toyota", "yaris"), VAUXHALL("vauxhall", "Vauxhall"),
    VOLKSWAGEN("volkswagen", "Volkswagen", "vw|golf|polo|tiguan|passat"), VOLVO("volvo", "Volvo");

    private val name1 = word(Board.plain(label).replace("-", " "))
    private val others = words.split('|').filter { it.isNotEmpty() }.map(::word)

    companion object {
        /** Choix « aucun logo » dans la fiche d'une voiture. */
        const val NONE = "aucun"

        fun of(v: Vehicle): Brand? = if (v.brand.isEmpty()) guess(v.name) else entries.find { it.id == v.brand }

        /** La marque écrite passe avant le modèle : « Dacia Espace » est une Dacia. */
        fun guess(name: String): Brand? = Board.plain(name).replace(Regex("[-_]"), " ").let { n -> entries.find { it.name1 in n } ?: entries.find { b -> b.others.any { it in n } } }
    }
}

private operator fun CharSequence.contains(r: Regex) = r.containsMatchIn(this)

private fun word(w: String) = Regex("(?<![\\p{L}\\p{N}])" + Regex.escape(w) + "(?![\\p{L}\\p{N}])")
