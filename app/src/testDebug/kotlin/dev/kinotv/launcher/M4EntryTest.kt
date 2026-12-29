package dev.kinotv.launcher

import android.content.ComponentCallbacks2
import dev.kinotv.core.model.*
import dev.kinotv.core.state.*
import dev.kinotv.launcher.storage.ImageCache
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[28])
class M4EntryTest {
 private val r=KinoReducer()
 private val layout=Layout.safeDefault(onboarded=true)
 private val home=UiState.initial(layout).copy(isResumed=true, isVisible=true, catalogLoaded=true,
     stateLoaded=true,items=DemoCatalog{it}.list("ru"))
 private val ready=home.copy(layout=layout.copy(features=Features(receiver=true)),
     capabilities=Capabilities(receiverIpcAvailable=true),
     receiverStatus=ReceiverSnapshot(sequence=4,installed=true,state=ReceiverConnectionState.ADVERTISED))
 private fun flow(s:UiState,vararg actions:Action)=actions.fold(s){st,a->r.reduce(st,a).next}
 private val inc=Action.IncomingSession("one","Sender A","1234")
 @Test fun B1_chooseFolderBeforePersisting() {
    val folders=listOf(Folder("a","One",listOf(home.items[1].id)), Folder("b","Two",listOf(home.items[2].id)))
    val state=home.copy(layout=layout.updateCurrentProfile{it.copy(folders=folders)})
    val menu=flow(state,Action.LongSelect,Action.Move(Direction.UP),Action.Select,Action.Move(Direction.DOWN))
    assertEquals("S05",menu.top.id)
    val result=r.reduce(menu,Action.Select)
    assertFalse("Persisted before choosing a destination",result.effects.any{it is Effect.Persist})
    assertEquals(folders,result.next.activeLayout.currentProfile().folders)
 }
 @Test fun B2_hideUiIsNotCriticalMemoryPressure() {
    val cache=ImageCache()
    cache.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
    assertFalse(cache.blurDisabledDueToMemory)
 }
 @Test fun B3_sixKeysCanOpenControls() {
    val atCapsule=flow(home,Action.Move(Direction.UP))
    assertEquals(dev.kinotv.core.state.FocusGraph.CAPSULE_CONTROLS,atCapsule.top.focus.node)
    assertEquals("S09",flow(atCapsule,Action.Select).top.id)
 }
 @Test fun R1_ignoreIncomingWhenDisabled() {
    val off=home.copy(receiverStatus=ReceiverSnapshot(state=ReceiverConnectionState.OFF))
    assertEquals("S02",flow(off,inc).top.id)
 }
 @Test fun R2_secondSenderCannotReplacePairing() {
    val b=flow(ready,inc,Action.IncomingSession("two","Sender B","9876"))
    assertEquals("one",b.receiverStatus.sessionId)
    assertEquals(1,b.stack.count{it.id=="S15"})
 }
 @Test fun R3_backCancelsAndLateAcceptanceCannotStart() {
    val b=flow(ready,inc,Action.Back,Action.SessionAccepted("one"))
    assertNotEquals("S16",b.top.id)
    assertNull(b.receiverStatus.pinDisplay)
 }
 @Test fun R4_staleEndCannotAnnounceUnregisteredService() {
    val stopped=ready.copy(receiverStatus=ReceiverSnapshot(state=ReceiverConnectionState.ERROR))
    assertEquals(ReceiverConnectionState.ERROR,flow(stopped,Action.SessionEnded("stale")).receiverStatus.state)
 }
 @Test fun R5_zeroSequenceCannotReplaceLiveSnapshot() {
    val b=flow(ready,Action.ReceiverChanged(ReceiverSnapshot(sequence=0,state=ReceiverConnectionState.OFF)))
    assertEquals(4L,b.receiverStatus.sequence)
 }
 @Test fun R6_acceptanceAloneDoesNotProvePlayback() {
    val b=flow(ready,inc,Action.SessionAccepted("one"))
    assertNotEquals(ReceiverConnectionState.STREAMING,b.receiverStatus.state)
 }
}
