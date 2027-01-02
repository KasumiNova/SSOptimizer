package github.kasuminova.ssoptimizer.common.save.xstream;

import com.thoughtworks.xstream.io.HierarchicalStreamWriter;
import com.thoughtworks.xstream.io.WriterWrapper;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;

/**
 * 为非 FastUtf8XmlWriter 提供基于前序节点编号的轻量栈追踪，取代 PathTracker 的 XPath 构造。
 */
public final class NodeIdTrackingWriter extends WriterWrapper implements NodeIdAwareWriter {

    private static final int INITIAL_DEPTH = 32;

    private int[] nodeIdStack = new int[INITIAL_DEPTH];
    private int   depth;
    private int   nextNodeId;

    public NodeIdTrackingWriter(final HierarchicalStreamWriter wrapped) {
        super(wrapped);
    }

    @Override
    public void startNode(final String name) {
        pushNode();
        super.startNode(name);
    }

    @Override
    public void startNode(final String name, final @Nullable Class clazz) {
        pushNode();
        super.startNode(name, clazz);
    }

    @Override
    public void endNode() {
        super.endNode();
        if (depth > 0) {
            depth--;
        }
    }

    @Override
    public int ssoptimizer$currentNodeId() {
        return depth == 0 ? 0 : nodeIdStack[depth - 1];
    }

    private void pushNode() {
        if (depth == nodeIdStack.length) {
            nodeIdStack = Arrays.copyOf(nodeIdStack, nodeIdStack.length * 2);
        }
        nodeIdStack[depth++] = ++nextNodeId;
    }

}
