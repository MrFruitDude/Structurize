package com.ldtteam.structurize.storage;

import com.google.common.collect.MapMaker;
import com.ldtteam.structurize.api.util.Log;
import com.ldtteam.structurize.blueprints.v1.Blueprint;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.LevelTickEvent;
import net.neoforged.bus.api.SubscribeEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.function.Consumer;

/**
 * Waits for blueprint futures to finish loading and then processes them.
 */
public class ServerFutureProcessor
{
    // An unloaded world can still have a producer handing us a future. Never retain it again.
    private static final Set<Level> closedLevels = Collections.newSetFromMap(new MapMaker().weakKeys().makeMap());
    private static final Queue<BlueprintProcessingData> blueprintConsumerQueue = new ArrayDeque<>();
    private static final Queue<BlueprintDataProcessingData> blueprintDataConsumerQueue = new ArrayDeque<>();
    private static final Queue<BlueprintListProcessingData> blueprintListConsumerQueue = new ArrayDeque<>();

    // Written under the queue lock so idle level ticks need only a volatile read.
    private static volatile boolean hasPending;

    public static synchronized void queueBlueprint(@NotNull final BlueprintProcessingData data)
    {
        if (!closedLevels.contains(data.level()))
        {
            blueprintConsumerQueue.add(data);
            hasPending = true;
        }
    }

    public static synchronized void queueBlueprintList(@NotNull final BlueprintListProcessingData data)
    {
        if (!closedLevels.contains(data.level()))
        {
            blueprintListConsumerQueue.add(data);
            hasPending = true;
        }
    }

    public static synchronized void queueBlueprintData(@NotNull final BlueprintDataProcessingData data)
    {
        if (!closedLevels.contains(data.level()))
        {
            blueprintDataConsumerQueue.add(data);
            hasPending = true;
        }
    }

    @SubscribeEvent
    public static void onLevelUnload(final LevelEvent.Unload event)
    {
        if (event.getLevel() instanceof ServerLevel level)
        {
            forget(level);
        }
    }

    @SubscribeEvent
    public static void onServerStopping(final ServerStoppingEvent event)
    {
        event.getServer().getAllLevels().forEach(ServerFutureProcessor::forget);
    }

    private static synchronized void forget(final Level level)
    {
        closedLevels.add(level);
        // The caller may share the future. Release our subscription without cancelling its work.
        blueprintConsumerQueue.removeIf(data -> data.level() == level);
        blueprintDataConsumerQueue.removeIf(data -> data.level() == level);
        blueprintListConsumerQueue.removeIf(data -> data.level() == level);
        refreshPending();
    }

    private static void refreshPending()
    {
        hasPending = !blueprintConsumerQueue.isEmpty() || !blueprintDataConsumerQueue.isEmpty() || !blueprintListConsumerQueue.isEmpty();
    }

    @SubscribeEvent
    public static void onWorldTick(final LevelTickEvent.Post event)
    {
        if (hasPending && event.getLevel() instanceof ServerLevel level)
        {
            process(blueprintConsumerQueue, level);
            process(blueprintDataConsumerQueue, level);
            process(blueprintListConsumerQueue, level);
        }
    }

    private static <T> void process(final Queue<? extends Pending<T>> queue, final Level level)
    {
        final Pending<T> data;
        synchronized (ServerFutureProcessor.class)
        {
            data = queue.peek();
            if (data == null || data.level() != level || !data.future().isDone())
            {
                return;
            }
            queue.remove();
            refreshPending();
        }

        final T value;
        try
        {
            value = data.future().get();
        }
        catch (final CancellationException ignored)
        {
            return;
        }
        catch (final InterruptedException e)
        {
            Thread.currentThread().interrupt();
            return;
        }
        catch (final ExecutionException e)
        {
            Log.getLogger().warn("Could not load queued blueprint", e.getCause());
            return;
        }
        data.consumer().accept(value);
    }

    private interface Pending<T>
    {
        Level level();
        Future<T> future();
        Consumer<T> consumer();
    }

    /**
     * Data to be processed.
     */
    public record BlueprintProcessingData(Future<Blueprint> blueprintFuture, Level level, Consumer<Blueprint> consumer) implements Pending<Blueprint>
    {
        @Override
        public Future<Blueprint> future()
        {
            return blueprintFuture;
        }
    }

    /**
     * Data to be processed.
     */
    public record BlueprintDataProcessingData(Future<byte[]> blueprintDataFuture, Level level, Consumer<byte[]> consumer) implements Pending<byte[]>
    {
        @Override
        public Future<byte[]> future()
        {
            return blueprintDataFuture;
        }
    }

    /**
     * Data to be processed.
     */
    public record BlueprintListProcessingData(Future<List<Blueprint>> blueprintFuture, Level level, Consumer<List<Blueprint>> consumer) implements Pending<List<Blueprint>>
    {
        @Override
        public Future<List<Blueprint>> future()
        {
            return blueprintFuture;
        }
    }
}
