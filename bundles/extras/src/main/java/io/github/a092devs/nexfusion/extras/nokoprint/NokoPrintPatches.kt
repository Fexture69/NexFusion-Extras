// Ported from kveld (GPL-3.0).
// Modified by a092devs for NexFusion Extras, December 2026.

package io.github.a092devs.nexfusion.extras.nokoprint

import io.github.a092devs.nexfusion.extras.nokoprint.ads.BlockAdsPatch
import io.github.a092devs.nexfusion.extras.nokoprint.files.RemoveExtraFilesPatch
import io.github.a092devs.nexfusion.extras.nokoprint.telemetry.BlockTrackersPatch
import io.github.a092devs.nexfusion.extras.nokoprint.sync.StopBackgroundSyncPatch
import io.github.a092devs.nexfusion.extras.nokoprint.stores.RemoveExtraStoresPatch
import io.github.a092devs.nexfusion.extras.nokoprint.network.PrinterCompatibleConnectionsPatch
import io.github.a092devs.nexfusion.extras.nokoprint.ui.SkipWelcomeScreenPatch

val NokoPrintPatches = arrayOf(
    BlockAdsPatch,
    RemoveExtraFilesPatch,
    BlockTrackersPatch,
    StopBackgroundSyncPatch,
    RemoveExtraStoresPatch,
    PrinterCompatibleConnectionsPatch,
    SkipWelcomeScreenPatch,
)

