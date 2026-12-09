package fixtures.loggmaskert

// Data class som markerer seg direkte som Loggmaskert uten egen toString.
data class LekkerPayload(val rå: String) : Loggmaskert

// Data class som markerer seg, men lener seg på den genererte toString-en.
// Kompilatoren er fornøyd, og verdien lekker.
data class LekkerFødselsnummer(val verdi: String) : Personopplysning

// Samme hull gjennom en kategori under rot-interfacet.
data class LekkerArrangørnavn(val verdi: String) : Stedsinformasjon

// En ny kategori under en kjent markør, definert her i scopet.
// Regelen ser gjennom hele arvekjeden, så markeringen arves også når klassen ikke peker direkte på en markør.
interface Helseinformasjon : Personopplysning

data class LekkerDiagnose(val verdi: String) : Helseinformasjon
