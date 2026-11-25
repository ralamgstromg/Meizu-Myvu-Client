package com.myvu.client.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.fragment.app.FragmentManager
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.myvu.client.ui.devices.DevicesContent
import com.myvu.client.ui.devices.DevicesViewModel
import com.myvu.client.ui.theme.MyvuTheme

/** Panel inferior con la misma lista que [DevicesActivity], para abrirla desde Chat, Notas y otras pantallas. */
class DeviceManagementBottomSheet : BottomSheetDialogFragment() {

    private val viewModel: DevicesViewModel by lazy { ViewModelProvider(this)[DevicesViewModel::class.java] }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        ComposeView(requireContext()).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed)
            setContent { MyvuTheme { DevicesContent(viewModel, onNavigate = { dismissAllowingStateLoss() }) } }
        }

    companion object {
        private const val TAG = "DeviceManagementBottomSheet"

        fun show(fragmentManager: FragmentManager) {
            if (fragmentManager.findFragmentByTag(TAG) != null) return
            DeviceManagementBottomSheet().show(fragmentManager, TAG)
        }
    }
}
