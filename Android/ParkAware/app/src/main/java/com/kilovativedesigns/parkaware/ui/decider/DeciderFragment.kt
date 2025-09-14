package com.kilovativedesigns.parkaware.ui.decider

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.navigation.navOptions
import com.google.firebase.auth.FirebaseAuth
import com.kilovativedesigns.parkaware.R
import kotlinx.coroutines.launch

class DeciderFragment : Fragment() {

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = View(requireContext()) // tiny placeholder

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        viewLifecycleOwner.lifecycleScope.launch {
            val authed = FirebaseAuth.getInstance().currentUser != null

            val opts = navOptions {
                // Don’t keep Decider on the back stack
                popUpTo(R.id.deciderFragment) { inclusive = true }
                launchSingleTop = true
            }

            if (!authed) {
                // Not signed in → go to Sign In
                findNavController().navigate(R.id.signInFragment, null, opts)
            } else {
                // Signed in → ALWAYS show Warning first
                findNavController().navigate(R.id.warningFragment, null, opts)
            }
        }
    }
}