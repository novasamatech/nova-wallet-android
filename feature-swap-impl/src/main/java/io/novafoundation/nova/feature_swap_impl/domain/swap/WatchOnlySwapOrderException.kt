package io.novafoundation.nova.feature_swap_impl.domain.swap

class WatchOnlySwapOrderException : IllegalStateException("The paying wallet is watch-only")
