package com.dika.app.di

import android.content.Context
import com.dika.app.agent.AgentTools
import com.dika.app.agent.CarPassportBuilder
import com.dika.app.agent.CarPassportStore
import com.dika.app.agent.LlmConnectionResolver
import com.dika.app.data.nativestack.VehicleKind
import com.dika.app.data.nativestack.VehicleKindMonitor
import com.dika.app.data.remote.OpenRouterClient
import com.dika.app.diagnostics.TraceAgentTelemetry
import com.dika.app.voice.VoiceGate
import com.dika.voice.agent.AgentBackend
import com.dika.voice.agent.AgentIdentity
import com.dika.voice.agent.AgentOrchestrator
import com.dika.voice.agent.AgentTelemetry
import com.dika.voice.agent.AgentToolbox
import com.dika.voice.agent.DayMemory
import com.dika.voice.agent.DriverMemory
import com.dika.voice.agent.LlmAgentBackend
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Named
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class AgentModule {
    @Binds abstract fun bindAgentToolbox(impl: AgentTools): AgentToolbox

    @Suppress("TooManyFunctions") // one provider per orchestrator composition port
    companion object {
        // Terse-mode signal for AgentOrchestrator: same speed source ActionDispatcher's
        // >80 km/h window-open gate uses. No new fid read — fail-soft to false on unknown speed.
        @Provides
        fun provideIsMoving(gate: VoiceGate): () -> Boolean =
            { (gate.vehicleSnapshot()?.speed ?: 0) > 0 }

        @Named("isHybrid")
        @Provides
        fun provideIsHybrid(monitor: VehicleKindMonitor): () -> Boolean =
            { monitor.kind.value == VehicleKind.HYBRID }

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

        @Provides
        @Singleton
        fun provideDayMemory(@ApplicationContext ctx: Context): DayMemory = DayMemory(ctx)

        @Provides
        @Singleton
        fun provideDriverMemory(@ApplicationContext ctx: Context): DriverMemory = DriverMemory(ctx)

        @Provides
        @Singleton
        fun provideAgentTelemetry(): AgentTelemetry = TraceAgentTelemetry

        @Provides
        @Singleton
        fun provideAgentBackend(
            client: OpenRouterClient,
            connections: LlmConnectionResolver,
            telemetry: AgentTelemetry,
        ): AgentBackend = LlmAgentBackend(client, connections, telemetry)

        @Provides
        @Singleton
        @Suppress("LongParameterList") // one provider assembles the orchestrator from its DI-provided ports
        fun provideAgentOrchestrator(
            backend: AgentBackend,
            tools: AgentToolbox,
            isMoving: () -> Boolean,
            identity: () -> AgentIdentity,
            memoryBlock: () -> String,
            dayMemory: DayMemory,
            @Named("carPassport") carPassport: () -> String?,
            @Named("liveVehicleTag") liveVehicleTag: () -> String?,
            @Named("carPassportDetached") carPassportDetached: () -> String?,
            @Named("isHybrid") isHybrid: () -> Boolean,
            telemetry: AgentTelemetry,
        ): AgentOrchestrator = AgentOrchestrator(
            backend = backend,
            tools = tools,
            isMoving = isMoving,
            identity = identity,
            memoryBlock = memoryBlock,
            dayMemory = dayMemory,
            carPassport = carPassport,
            liveVehicleTag = liveVehicleTag,
            carPassportDetached = carPassportDetached,
            isHybrid = isHybrid,
            telemetry = telemetry,
        )
    }
}
