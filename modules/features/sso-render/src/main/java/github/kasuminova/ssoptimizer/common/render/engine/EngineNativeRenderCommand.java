package github.kasuminova.ssoptimizer.common.render.engine;

import github.kasuminova.ssoptimizer.bridge.draw.EngineNativeExecutor;
import github.kasuminova.ssoptimizer.common.render.engine.EngineInstanceCollector.CollectedBatch;
import github.kasuminova.ssoptimizer.common.render.queue.NativeRenderCommand;

final class EngineNativeRenderCommand implements NativeRenderCommand {
    private final CollectedBatch batch;

    EngineNativeRenderCommand(final CollectedBatch batch) {
        this.batch = batch;
    }

    @Override
    public void execute() {
        EngineBatch.getInstance().logBatchStats(batch);
        if (!batch.isEmpty()) {
            EngineNativeExecutor.INSTANCE.execute(batch);
        }
    }
}
