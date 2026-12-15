package com.vsense.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.vsense.app.Assistant
import com.vsense.app.FrameKeeper
import com.vsense.app.KnownFaces
import com.vsense.app.ProfilePrefs
import com.vsense.app.Store
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun KnownFacesScreen(profile: String, onCapture: (String) -> Unit) {
    var name by remember(profile) { mutableStateOf("") }
    var consent by remember(profile) { mutableStateOf(false) }
    var people by remember(profile) { mutableStateOf(KnownFaces.entries(profile)) }
    var remove by remember(profile) { mutableStateOf<String?>(null) }
    var error by remember(profile) { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Known faces", style = MaterialTheme.typography.headlineSmall)
        Dim("Names and encrypted face templates stay on this phone. From the camera, say “Who is in front of me?” or tap Recognize a face.")
        SwitchRow("Announce known faces automatically", ProfilePrefs.announceKnownFaces) {
            ProfilePrefs.announceKnownFaces = it
            ProfilePrefs.save()
        }
        OutlinedTextField(name, { name = it.take(50) }, Modifier.fillMaxWidth(), singleLine = true,
            label = { Text("Name to announce") })
        SwitchRow("This person agrees to be enrolled on this phone", consent) { consent = it }
        GradientButton("Capture face samples", enabled = consent && name.isNotBlank()) { onCapture(name.trim()) }
        for (person in people) {
            Text(person.name, style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { remove = person.name }) { Text("Remove ${person.name}") }
        }
        if (error.isNotEmpty()) Text(error)
    }
    remove?.let { person ->
        AlertDialog(onDismissRequest = { remove = null }, title = { Text("Remove $person?") },
            text = { Text("Their face templates will be deleted from this phone.") },
            confirmButton = { TextButton(onClick = {
                remove = null
                scope.launch {
                    try {
                        people = withContext(Dispatchers.IO) {
                            KnownFaces.remove(profile, person)
                            KnownFaces.entries(profile)
                        }
                        error = ""
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        error = "The saved face could not be removed."
                    }
                }
            }) { Text("Remove") } },
            dismissButton = { TextButton(onClick = { remove = null }) { Text("Cancel") } })
    }
}

@Composable
internal fun CaptureFaceSamples(profile: String, name: String, cameraReady: Boolean, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var first by remember(profile, name) { mutableStateOf<FloatArray?>(null) }
    var firstTime by remember(profile, name) { mutableLongStateOf(0) }
    var busy by remember(profile, name) { mutableStateOf(false) }
    Text("Enroll $name", style = MaterialTheme.typography.titleMedium)
    GradientButton(if (first == null) "Capture first sample" else "Capture second sample", enabled = cameraReady && !busy) {
        val frame = FrameKeeper.recentFaceEnrollment(4_000)
        if (frame == null || frame.time <= firstTime) {
            Assistant.say("Wait for a fresh camera view, then try again.")
            return@GradientButton
        }
        busy = true
        scope.launch {
            try {
                val sample = withContext(Dispatchers.IO) { KnownFaces.embedding(ctx, frame) }
                val previous = first
                if (previous == null) {
                    first = sample
                    firstTime = frame.time
                    Assistant.say("First sample captured. Ask $name to shift slightly, then capture the second sample.")
                } else if (KnownFaces.similarity(previous, sample) < 0.50f) {
                    Assistant.say("These samples don't match clearly. Aim at $name and try the second sample again.")
                } else {
                    withContext(Dispatchers.IO) {
                        if (Store.currentUser?.id == profile) KnownFaces.add(profile, name, listOf(previous, sample))
                    }
                    if (Store.currentUser?.id == profile) { Assistant.say("Saved $name on this phone."); onDone() }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (problem: KnownFaces.CaptureProblem) {
                Assistant.say(problem.message.orEmpty())
            } catch (problem: IllegalArgumentException) {
                Assistant.say(problem.message ?: "Could not save the face samples.")
            } catch (_: Exception) {
                Assistant.say("Could not process this face. Try another camera view.")
            } finally {
                busy = false
            }
        }
    }
    TextButton(onClick = onDone) { Text("Cancel face enrollment") }
}
