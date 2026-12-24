package io.novafoundation.nova.infrastructure.attestation.profile3

import java.io.IOException

/** Request preparation failed before anything was sent. */
class Profile3PreparationException(cause: Throwable) : IOException("Profile-3 request preparation failed", cause)
