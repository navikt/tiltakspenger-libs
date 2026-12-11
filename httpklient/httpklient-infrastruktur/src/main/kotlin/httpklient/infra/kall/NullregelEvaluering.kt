package no.nav.tiltakspenger.libs.httpklient.infra.kall

/** Sant hvis [statusCode] skal gi `null`-body uten deserialisering etter denne regelen. */
internal fun Nullregel.girNullVedStatus(statusCode: Int): Boolean = when (this) {
    is Nullregel.VedStatus -> statusCode in statuser
    Nullregel.VedJsonNull -> false
    is Nullregel.VedStatusEllerJsonNull -> statusCode in statuser
}

/** Sant hvis JSON-verdien `null` på en status godtatt av [Statusregel] skal gi `null`-body. */
internal fun Nullregel.tillaterJsonNull(): Boolean = when (this) {
    is Nullregel.VedStatus -> false
    Nullregel.VedJsonNull, is Nullregel.VedStatusEllerJsonNull -> true
}
