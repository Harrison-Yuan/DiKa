package com.dika.app.di

import com.dika.app.agent.AgentBackend
import com.dika.app.agent.CarPassportBuilder
import com.dika.app.agent.CarPassportStore
import com.dika.app.agent.DriverMemory
import com.dika.app.agent.LlmAgentBackend
import com.dika.app.voice.AgentIdentity
import com.dika.app.voice.VoiceGate
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AgentModule {
    @Binds abstract fun bindAgentBackend(impl: LlmAgentBackend): AgentBackend

    companion object {
        // Terse-mode signal for AgentOrchestrator: same speed source ActionDispatcher's
        // >80 km/h window-open gate uses. No new fid read — fail-soft to false on unknown speed.
        @Provides
        fun provideIsMoving(gate: VoiceGate): () -> Boolean =
            { (gate.vehicleSnapshot()?.speed ?: 0) > 0 }

        // Driver facts for the system prompt. Read lazily per turn so a remember_fact call
        // shows up in the very next prompt without rebuilding the orchestrator.
        @Provides
        @Singleton
        fun provideDriverMemoryBlock(memory: DriverMemory, identity: () -> AgentIdentity): () -> String =
            { memory.promptBlock(identity().language) }

        // Stable slow-changing Car Passport injected into System[1].
        @Named("carPassport")
        @Provides
        @Singleton
        fun provideCarPassport(
            store: CarPassportStore,
            identity: () -> AgentIdentity,
        ): () -> String? =
            { store.current(language = identity().language) }

        // Detached Car Passport without personal lists (places/automations) for automation turns.
        @Named("carPassportDetached")
        @Provides
        @Singleton
        fun provideCarPassportDetached(
            store: CarPassportStore,
            identity: () -> AgentIdentity,
        ): () -> String? =
            { store.current(includePersonalLists = false, language = identity().language) }

        // Live per-turn micro-tag attached to the User message.
        @Named("liveVehicleTag")
        @Provides
        fun provideLiveVehicleTag(gate: VoiceGate, identity: () -> AgentIdentity): () -> String? =
            { CarPassportBuilder.liveMicroTag(gate.vehicleSnapshot(), identity().language) }
    }
}
