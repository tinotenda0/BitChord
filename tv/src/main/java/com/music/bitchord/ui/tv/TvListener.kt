package com.music.bitchord.ui.tv

import com.music.bitchord.auth.GoogleAccountSession
import com.music.bitchord.auth.YouTubeProfile

/**
 * Whether [profile] is who the app is already being used as. The active id can be a stand-in from
 * before YouTube said who they are; the account then knows which profile took its place.
 */
internal fun isCurrentListener(
    account: GoogleAccountSession,
    profile: YouTubeProfile,
    activeAccountId: String?,
    activeProfileId: String?,
): Boolean = account.accountId == activeAccountId && (
    profile.profileId == activeProfileId ||
        (account.profiles.none { it.profileId == activeProfileId } && account.activeProfileId == profile.profileId)
    )
