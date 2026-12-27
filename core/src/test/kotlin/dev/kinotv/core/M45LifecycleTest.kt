package dev.kinotv.core

import dev.kinotv.core.model.*
import dev.kinotv.core.state.*
import org.junit.Assert.*
import org.junit.Test

class M45LifecycleTest {
    private val reducer=KinoReducer()
    private val off=Layout.safeDefault(onboarded=true)
    private val visible=off.copy(features=Features(receiver=true,receiverMode="visible"))
    private val boot=UiState.initial(off,Capabilities(receiverIpcAvailable=true))
    private fun snapshot(state:ReceiverConnectionState, seq:Long, epoch:String="A") =
        ReceiverSnapshot(state=state,sequence=seq,instanceId=epoch,installed=true,
            supportedModes=setOf(ReceiverMode.OFF,ReceiverMode.VISIBLE,ReceiverMode.ALWAYS))
    @Test fun missingAtBootMustBeReported() {
        val missing=ReceiverSnapshot(state=ReceiverConnectionState.MISSING,installed=false)
        assertEquals(ReceiverConnectionState.MISSING,reducer.reduce(boot,Action.ReceiverChanged(missing)).next.receiverStatus.state)
    }
    private fun verifyRestores(mode:ReceiverMode) {
        val saved=visible.copy(features=Features(receiver=true,receiverMode=mode.name.lowercase()))
        val events=listOf(Action.Boot(),Action.Visibility(true),Action.Resume(),Action.StateReady(saved),
            Action.ReceiverChanged(snapshot(ReceiverConnectionState.OFF,0)))
        val commands=mutableListOf<ReceiverMode>()
        val finish=events.fold(boot){s,a->
            val result=reducer.reduce(s,a)
            commands.addAll(result.effects.filterIsInstance<Effect.SetReceiverMode>().map{it.mode})
            result.next
        }
        assertEquals(mode,finish.desiredReceiverMode)
        assertEquals("cold start with saved mode",listOf(mode),commands)
    }
    @Test fun visibleRestoredAfterAsyncLoad()=verifyRestores(ReceiverMode.VISIBLE)
    @Test fun alwaysRestoredAfterAsyncLoad()=verifyRestores(ReceiverMode.ALWAYS)
    @Test fun lateStreamingCannotOverrideOff() {
        val st=boot.copy(stateLoaded=true,receiverStatus=snapshot(ReceiverConnectionState.OFF,3))
        val late=snapshot(ReceiverConnectionState.STREAMING,4).copy(sessionId="old",registered=true)
        val t=reducer.reduce(st,Action.ReceiverChanged(late))
        assertEquals(ReceiverConnectionState.OFF,t.next.receiverStatus.state)
        assertFalse(t.effects.any{ it is Effect.OpenReceiverSessionUi })
    }
    @Test fun staleEpochIsNotReaccepted() {
        val old=snapshot(ReceiverConnectionState.ADVERTISED,10,"A")
        val st=boot.copy(layout=visible,stateLoaded=true,desiredReceiverMode=ReceiverMode.VISIBLE,receiverStatus=old)
        val newActive=reducer.reduce(st,Action.ReceiverChanged(snapshot(ReceiverConnectionState.ADVERTISED,1,"B"))).next
        assertEquals("B",newActive.receiverStatus.instanceId)
        val result=reducer.reduce(newActive,Action.ReceiverChanged(old.copy(sequence=11)))
        assertEquals("B",result.next.receiverStatus.instanceId)
    }
}
