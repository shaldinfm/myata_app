package com.example.musicplayerapp.fragments

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.example.musicplayerapp.MainActivity
import com.example.musicplayerapp.R
import com.example.musicplayerapp.data.MyataHosts
import com.example.musicplayerapp.data.ThemeStore
import com.example.musicplayerapp.data.lastfm.LastfmConfig
import com.example.musicplayerapp.data.lastfm.LastfmLink
import com.example.musicplayerapp.data.lastfm.PrefsLastfmSessionStore
import com.example.musicplayerapp.ui.lastfm.LastfmScreenState
import com.example.musicplayerapp.data.report.ReportConfig
import com.example.musicplayerapp.data.supabase.AccountRefresh
import com.example.musicplayerapp.data.supabase.EmailAuthBackend
import com.example.musicplayerapp.data.supabase.IdentityStore
import com.example.musicplayerapp.data.supabase.KnownAccount
import com.example.musicplayerapp.databinding.FragmentSettingsBinding
import com.example.musicplayerapp.ui.profile.ProfileRoute
import com.example.musicplayerapp.ui.settings.SettingsProfileRow
import com.example.musicplayerapp.ui.sleeptimer.SleepTimerState
import com.example.musicplayerapp.ui.sleeptimer.SleepTimerText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * settings 2517:2758 / 2517:3725 - the shell the 40x40 header control now opens.
 *
 * ## Why this is the parent of the profile
 *
 * Nothing in the FINAL Figma file shows how `settings` is reached, and there is
 * no spare control to reach it with: the second 40x40 node in the HOME and
 * ABOUT US headers is `visible: false` and sits at exactly the same coordinates
 * as the one that ships. What the file *does* say is that `settings` draws
 * `Row / Профиль` as its first row, with a value and a chevron - so the profile
 * is a destination inside settings rather than a sibling of it. G1 follows that:
 * one control, pointing at the parent, and the profile one tap further in.
 *
 * ## Every row here does something
 *
 * The frozen frame has five sections, and this now draws all five - Аккаунт,
 * Внешний вид, Воспроизведение, Интеграции (G6b P3a) and Прочее. What is still
 * absent is individual rows inside them, `Качество потока` and `О приложении`.
 * See `fragment_settings.xml` for why those are absent rather than inert - the
 * short version is that an inert row here would have to state a fact about a
 * feature with no implementation to make the fact true.
 *
 * Two of the rows are conditional on this build having something behind them:
 * `Сообщить о проблеме` needs a report endpoint and `Last.fm` needs Last.fm
 * credentials. Neither is present on CI or in a fresh clone, and in that state
 * both the row and its section heading are gone rather than dead.
 *
 * ## What it reads, and when
 *
 * [ProfileRoute.destination] on every resume, off the main thread. That is not a
 * new cost: it is the same call the header control made on every tap before G1,
 * including its reconciliation, so the identity work per visit is unchanged - it
 * has only moved from the tap to the screen the tap now opens. Nothing here can
 * mint an identity, for the reasons `ProfileRoute` sets out.
 *
 * On resume rather than on create, because both of the values this screen shows
 * can change while it is on the back stack: the appearance is chosen one
 * destination deeper, and the profile row's value changes when somebody signs in
 * or out and comes back.
 */
class SettingsFragment : Fragment() {

    private var _binding: FragmentSettingsBinding? = null
    private val binding get() = _binding!!

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        _binding = FragmentSettingsBinding.inflate(inflater, container, false)

        // The 64dp band sits below the status bar, as on every pushed destination.
        // systemBars() OR displayCutout() for the reason profile-guest gives: the
        // status bar normally covers a top cutout, but that is the platform being
        // helpful rather than a guarantee.
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.settingsRoot) { v, insets ->
            val bars = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(v.paddingLeft, bars.top, v.paddingRight, v.paddingBottom)

            // This screen hides the bottom bar, so nothing else is reserving the
            // system navigation inset - the scroll clears it itself.
            val scroll = binding.settingsScroll
            scroll.setPadding(
                scroll.paddingLeft,
                scroll.paddingTop,
                scroll.paddingRight,
                resources.getDimensionPixelSize(R.dimen.content_bottom_clearance) + bars.bottom,
            )
            insets
        }

        // Back returns to whatever opened this - HOME, ABOUT US or the empty
        // COLLECTION - which is what popBackStack does and what a hardcoded
        // destination would get wrong for two of the three.
        binding.settingsBack.setOnClickListener { findNavController().popBackStack() }

        // The same routing the header control used to run on its own. The row and
        // its value therefore agree by construction: onResume asks the question
        // once and uses the one answer for both.
        binding.settingsRowProfile.setOnClickListener { ProfileRoute.open(this) }

        binding.settingsRowTheme.setOnClickListener {
            findNavController().navigate(R.id.action_settings_to_settings_appearance)
        }

        // The same sheet the PLAYER overflow opens, over the same state. Not a
        // second screen and not a second copy - see docs/SLEEP-TIMER-3.6.6.md.
        binding.settingsRowSleepTimer.setOnClickListener {
            SleepTimerSheet.show(parentFragmentManager)
        }

        // `Прочее > Сообщить о проблеме` (G3). The same destination in the same
        // state the PLAYER overflow opens - one screen, two frozen doors.
        //
        // The row is drawn only when this build has a report endpoint. That is the
        // rule this file has lived under since G1, applied to a case G1 did not
        // have: a form that cannot post is a feature that does not exist, and the
        // row would then be stating that it does. `SettingsLayoutTest` holds both
        // halves of it.
        binding.settingsRowReportProblem.visibility =
            if (ReportConfig.isConfigured) View.VISIBLE else View.GONE
        binding.settingsRowReportProblem.setOnClickListener {
            findNavController().navigate(R.id.action_settings_to_report_problem)
        }

        // Always drawn, which is why `Прочее` no longer hides with the row above.
        binding.settingsRowPrivacyPolicy.setOnClickListener {
            startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse(MyataHosts.PRIVACY_POLICY))
                    .addCategory(Intent.CATEGORY_BROWSABLE)
            )
        }

        // `Интеграции > Last.fm` (G6b P3a). Same rule as the report row one step
        // above: the section and its row are drawn only when this build has Last.fm
        // credentials, because a build without them has no Last.fm in it at all and
        // the row would be describing a screen the listener cannot use.
        //
        // `LastfmConfig.isConfigured` is the whole gate - it is false on CI and on
        // every fresh clone, which is the state this repo builds in by default.
        // `SettingsLayoutTest` holds the layout half of the claim and
        // `LastfmEntryPointTest` this runtime half.
        binding.settingsRowLastfm.visibility =
            if (LastfmConfig.isConfigured) View.VISIBLE else View.GONE
        binding.settingsSectionIntegrations.visibility = binding.settingsRowLastfm.visibility
        binding.settingsRowLastfm.setOnClickListener {
            findNavController().navigate(R.id.action_settings_to_settings_lastfm)
        }

        // The value follows the service's own state, so a timer that expires or is
        // cancelled while this screen is open updates the row without a resume.
        (activity as? MainActivity)?.viewModel?.sleepTimer?.observe(viewLifecycleOwner) {
            renderSleepTimerValue(it)
        }

        return binding.root
    }

    // onStart rather than onResume: a screen arriving through the crossfade is held
    // at STARTED until its enter animation ends, so values painted on resume showed
    // the layout's defaults («Не вошли», «Системная») for the length of the fade.
    // onStart runs inside the transaction - the first frame has the real values -
    // and still on every return, from a subpage or from the background.
    override fun onStart() {
        super.onStart()

        // Synchronous: one SharedPreferences lookup, which is a hash-map read after
        // the first load. Nothing about the appearance is remote.
        binding.settingsRowThemeValue.setText(ThemeStore.read(requireContext()).labelRes())

        // Reconcile on the way in, for the same reason the sheet does: an expired
        // timer must not be drawn as an armed one on a screen just opened.
        (activity as? MainActivity)?.viewModel?.let { vm ->
            vm.syncSleepTimer()
            renderSleepTimerValue(vm.sleepTimer.value)
        }

        renderProfileValue()
        renderLastfmValue()
    }

    /**
     * The Last.fm row's value, from `lastfm_session` (G6b P3b).
     *
     * A read of local preferences and the clock - never a request. The same mapping
     * the Last.fm card uses, so the row and the card cannot disagree, and recomputed
     * on every resume, so coming back from linking shows the account at once.
     */
    private fun renderLastfmValue() {
        if (!LastfmConfig.isConfigured) return
        val link = LastfmLink.of(
            PrefsLastfmSessionStore(requireContext()).read(),
            System.currentTimeMillis(),
        )
        binding.settingsRowLastfmValue.text = when (val value = LastfmScreenState.rowValueFor(link)) {
            is LastfmScreenState.RowValue.Res -> getString(value.id)
            is LastfmScreenState.RowValue.Text -> value.text
        }
    }

    /**
     * Fills in the `Row / Профиль` value.
     *
     * The address is the session's, reached through the path the account card
     * already uses - `currentAccount()`, then [SettingsProfileRow] over
     * `ProfileAccount.email`. It is deliberately not read from `IdentityStore`,
     * which does not have one: `markRegistered` persists a uid and nothing else,
     * and adding an address to it for a settings row would be moving an identity
     * contract to suit a label.
     *
     * Ordering is `ProfileAuthenticatedFragment.verifySession`'s exactly -
     * routing (which reconciles) first, the session read second - so the two
     * screens cannot disagree about who this device is.
     *
     * Neither call reaches a network. `currentAccount()` is
     * `client.auth.currentUserOrNull()` plus two field reads - the same accessor
     * `currentUid()` documents as "reads what the Auth plugin holds and makes no
     * request" - so nothing here fetches an address, and nothing here writes.
     *
     * ## The address is proven to belong to the identity that was routed
     *
     * The routing decision and the session read are two separate reads, and a
     * sign-out or a sign-in on another thread can land between them. That would
     * pair X's decision with Y's address: the row would show an account this
     * install is no longer registered as, while the tap - which re-decides -
     * opened the guest profile.
     *
     * So the account is only used when its uid is the uid the routing settled on.
     * `AccountInfo` carries that uid already, which is why this needs nothing new
     * from the auth or identity contracts. A mismatch is not an error state: it
     * degrades to `Вошли`, which is still true of an install the routing has just
     * concluded is registered.
     *
     * What remains, and is inherent rather than a defect, is that the value is a
     * snapshot: the identity can change while the screen sits on the back stack.
     * That cannot mislead a tap, because `ProfileRoute.open` decides again from
     * scratch, and the row is recomputed on every resume.
     *
     * A failure to reach the session is not an error state here either. The row
     * falls back to `Вошли` or `Не вошли`, both of which are true statements, and
     * neither of which needs a retry.
     */
    private fun renderProfileValue() {
        // The account this process last verified, before the first frame - so the row never
        // shows its layout default on the way in. The routed read below still decides.
        if (!KnownAccount.isEmpty) {
            KnownAccount.of(IdentityStore.state(requireContext()))?.let { known ->
                showProfileValue(SettingsProfileRow.value(true, true, known.displayName))
            }
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val value = withContext(Dispatchers.IO) {
                val context = requireContext()
                val signedIn =
                    ProfileRoute.destination(context) == R.id.profile_authenticated

                // Re-read after the routing, which is what reconciliation may have
                // changed. This is the uid the decision above was actually taken on.
                val settledUid = IdentityStore.state(context).uid

                val account = if (!signedIn) {
                    null
                } else {
                    runCatching { EmailAuthBackend.api(context).storedAccount() }
                        .getOrNull()
                        ?.takeIf { it.uid == settledUid }
                }
                if (account != null) KnownAccount.remember(account)
                else if (!signedIn) KnownAccount.forget()
                // Routed to the account but its name unreadable this instant: the name this
                // process verified for the same uid is still the truer answer than `Вошли`.
                val shown = account ?: if (signedIn) KnownAccount.of(IdentityStore.state(context)) else null
                SettingsProfileRow.value(signedIn, shown != null, shown?.displayName)
            }

            if (_binding == null) return@launch
            showProfileValue(value)

            // An account surface: bring the session's copy up to date with the server once,
            // so a name changed elsewhere shows here - and on HOME and the card - without a
            // new sign-in. Null means offline or nothing newer; the row stays as drawn.
            if (value is SettingsProfileRow.Value.SignedOut) return@launch
            val refreshed = withContext(Dispatchers.IO) {
                runCatching { AccountRefresh.refresh(requireContext().applicationContext) }.getOrNull()
            } ?: return@launch
            if (_binding == null) return@launch
            showProfileValue(SettingsProfileRow.value(true, true, refreshed.displayName))
        }
    }

    private fun showProfileValue(value: SettingsProfileRow.Value) {
        binding.settingsRowProfileValue.text = when (value) {
            SettingsProfileRow.Value.SignedOut ->
                getString(R.string.settings_profile_signed_out)

            SettingsProfileRow.Value.SignedIn ->
                getString(R.string.settings_profile_signed_in)

            SettingsProfileRow.Value.Unnamed ->
                getString(R.string.profile_account_name_fallback)

            is SettingsProfileRow.Value.Name -> value.name
        }
    }

    /**
     * `Row / Таймер сна`'s value.
     *
     * `Выключен` is the frozen frame's own string. The frame never draws the
     * armed case, so `Осталось 24 мин` is new (owner decision D3) - and the
     * number in it comes from [SleepTimerText], which is the same formatter the
     * PLAYER menu row and the sheet use. That is what stops the two entry points
     * rounding the same deadline differently.
     */
    private fun renderSleepTimerValue(state: SleepTimerState?) {
        val binding = _binding ?: return
        val armed = state as? SleepTimerState.Armed
        binding.settingsRowSleepTimerValue.text = if (armed == null) {
            getString(R.string.settings_sleep_timer_off)
        } else {
            getString(
                R.string.settings_sleep_timer_active,
                SleepTimerText.remaining(
                    requireContext(), armed, android.os.SystemClock.elapsedRealtime()
                ),
            )
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
