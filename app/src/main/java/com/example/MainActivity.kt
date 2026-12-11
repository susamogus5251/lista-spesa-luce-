package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.NearbyStoresService
import com.example.data.StoreOffersMatcherRepository
import com.example.data.local.AppDatabase
import com.example.data.local.LocalFamilyRepository
import com.example.firebase.configureAppCheck
import com.example.notifications.FamilyNotificationHelper
import com.example.ui.screens.MainAppScreen
import com.example.ui.screens.ProfileRegistrationScreen
import com.example.ui.theme.SpesaVicinoTheme
import com.example.viewmodel.FamilyShoppingViewModel
import kotlinx.coroutines.flow.map

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check for Firebase AI Logic before any UI or ViewModels
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            SpesaVicinoTheme {
                AppNavigation()
            }
        }
    }
}

private sealed interface ProfileGateState {
    data object Loading : ProfileGateState
    data object Unregistered : ProfileGateState
    data class Active(val profile: com.example.model.LocalUserProfile) : ProfileGateState
}

@Composable
fun AppNavigation() {
    val context = LocalContext.current
    val repository = remember(context) {
        LocalFamilyRepository(AppDatabase.getInstance(context))
    }

    val gateState by remember(repository) {
        repository.observeActiveProfile().map { prof ->
            if (prof == null) ProfileGateState.Unregistered else ProfileGateState.Active(prof)
        }
    }.collectAsStateWithLifecycle(initialValue = ProfileGateState.Loading)

    val existingProfiles by remember(repository) {
        repository.observeAllProfiles()
    }.collectAsStateWithLifecycle(initialValue = emptyList())

    when (val state = gateState) {
        is ProfileGateState.Loading -> {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }

        is ProfileGateState.Unregistered -> {
            val initialId = remember { repository.generateUniqueProfileId() }
            ProfileRegistrationScreen(
                existingProfiles = existingProfiles,
                generatedProfileId = initialId,
                onRegenerateId = { repository.generateUniqueProfileId() },
                onRegisterProfile = { username, profileId ->
                    repository.registerOrActivateProfile(username, profileId)
                },
                onSelectExistingProfile = { profile ->
                    repository.activateExistingProfile(profile)
                }
            )
        }

        is ProfileGateState.Active -> {
            val profile = state.profile
            key(profile.profileId) {
                val viewModel: FamilyShoppingViewModel = viewModel(
                    key = profile.profileId,
                    factory = viewModelFactory {
                        initializer {
                            val app = checkNotNull(this[APPLICATION_KEY]) {
                                "APPLICATION_KEY missing from CreationExtras"
                            }
                            FamilyShoppingViewModel(
                                appContext = app,
                                repository = repository,
                                storesService = NearbyStoresService(app),
                                offersMatcher = StoreOffersMatcherRepository(),
                                notificationHelper = FamilyNotificationHelper(app),
                                initialProfile = profile
                            )
                        }
                    }
                )
                MainAppScreen(viewModel = viewModel)
            }
        }
    }
}
