package com.winlator.xserver.extensions;

import static com.winlator.xserver.XClientRequestHandler.RESPONSE_CODE_SUCCESS;

import android.util.SparseArray;

import com.winlator.xconnector.XInputStream;
import com.winlator.xconnector.XOutputStream;
import com.winlator.xconnector.XStreamLock;
import com.winlator.xserver.Pixmap;
import com.winlator.xserver.Window;
import com.winlator.xserver.XClient;
import com.winlator.xserver.XResource;
import com.winlator.xserver.XResourceManager;
import com.winlator.xserver.XServer;
import com.winlator.xserver.errors.BadAlloc;
import com.winlator.xserver.errors.BadImplementation;
import com.winlator.xserver.errors.BadMatch;
import com.winlator.xserver.errors.BadPixmap;
import com.winlator.xserver.errors.BadValue;
import com.winlator.xserver.errors.BadWindow;
import com.winlator.xserver.errors.XRequestError;
import com.winlator.xserver.events.Event;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * NEX implementation of the X11 SHAPE 1.1 extension.
 *
 * Client regions are retained per window. Effective clip rectangles are exposed to
 * the GLES renderer and effective input regions are applied by Window.containsPoint.
 */
public final class ShapeExtension extends Extension
        implements XResourceManager.OnResourceLifecycleListener {
    public static final byte MAJOR_VERSION = 1;
    public static final byte MINOR_VERSION = 1;

    private static final int QUERY_VERSION = 0;
    private static final int RECTANGLES = 1;
    private static final int MASK = 2;
    private static final int COMBINE = 3;
    private static final int OFFSET = 4;
    private static final int QUERY_EXTENTS = 5;
    private static final int SELECT_INPUT = 6;
    private static final int INPUT_SELECTED = 7;
    private static final int GET_RECTANGLES = 8;

    private static final int BOUNDING = 0;
    private static final int CLIP = 1;
    private static final int INPUT = 2;

    private static final int SET = 0;
    private static final int UNION = 1;
    private static final int INTERSECT = 2;
    private static final int SUBTRACT = 3;
    private static final int INVERT = 4;

    private static final int MAX_RECTANGLES = 8192;
    private static final int MAX_GRID_CELLS = 65536;
    private static final String TAG_PREFIX = "nex.shape.";

    private final Map<Integer, Map<Integer, List<Rect>>> clientRegions = new HashMap<>();
    private final SparseArray<ArrayList<XClient>> selectedClients = new SparseArray<>();
    private final Set<XClient> trackedClients = new HashSet<>();

    private static final class Rect {
        final int x;
        final int y;
        final int width;
        final int height;

        Rect(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        int right() { return x + width; }
        int bottom() { return y + height; }
    }

    private final class ShapeNotify extends Event {
        private final int windowId;
        private final int kind;
        private final int[] extents;
        private final boolean shaped;

        ShapeNotify(int windowId, int kind, int[] extents, boolean shaped) {
            super(getFirstEventId());
            this.windowId = windowId;
            this.kind = kind;
            this.extents = extents;
            this.shaped = shaped;
        }

        @Override
        public void send(short sequenceNumber, XOutputStream outputStream) throws IOException {
            try (XStreamLock lock = outputStream.lock()) {
                outputStream.writeByte(getFirstEventId());
                outputStream.writeByte(kind);
                outputStream.writeShort(sequenceNumber);
                outputStream.writeInt(windowId);
                outputStream.writeShort(extents[0]);
                outputStream.writeShort(extents[1]);
                outputStream.writeShort(extents[2]);
                outputStream.writeShort(extents[3]);
                outputStream.writeInt(0); // CurrentTime
                outputStream.writeByte(shaped ? 1 : 0);
                outputStream.writePad(11);
            }
        }
    }

    public ShapeExtension(XServer xServer, byte majorOpcode) {
        super(xServer, majorOpcode);
        xServer.windowManager.addOnResourceLifecycleListener(this);
    }

    @Override
    public String getName() {
        return "SHAPE";
    }

    @Override
    public byte getEventCount() {
        return 1;
    }

    @Override
    public void handleRequest(XClient client, XInputStream inputStream,
                              XOutputStream outputStream) throws IOException, XRequestError {
        switch (client.getRequestData() & 0xff) {
            case QUERY_VERSION:
                queryVersion(client, inputStream, outputStream);
                break;
            case RECTANGLES:
                shapeRectangles(client, inputStream);
                break;
            case MASK:
                shapeMask(client, inputStream);
                break;
            case COMBINE:
                shapeCombine(client, inputStream);
                break;
            case OFFSET:
                shapeOffset(client, inputStream);
                break;
            case QUERY_EXTENTS:
                queryExtents(client, inputStream, outputStream);
                break;
            case SELECT_INPUT:
                selectInput(client, inputStream);
                break;
            case INPUT_SELECTED:
                inputSelected(client, inputStream, outputStream);
                break;
            case GET_RECTANGLES:
                getRectangles(client, inputStream, outputStream);
                break;
            default:
                throw new BadImplementation();
        }
    }

    private void queryVersion(XClient client, XInputStream inputStream,
                              XOutputStream outputStream) throws IOException {
        client.skipRequest();
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeShort(MAJOR_VERSION);
            outputStream.writeShort(MINOR_VERSION);
            outputStream.writePad(20);
        }
    }

    private void shapeRectangles(XClient client, XInputStream inputStream)
            throws IOException, XRequestError {
        int operation = inputStream.readUnsignedByte();
        int kind = inputStream.readUnsignedByte();
        int ordering = inputStream.readUnsignedByte();
        inputStream.skip(1);
        int windowId = inputStream.readInt();
        int xOffset = inputStream.readShort();
        int yOffset = inputStream.readShort();
        validateKind(kind);
        validateOperation(operation);
        if (ordering < 0 || ordering > 3) throw new BadValue(ordering);

        Window window = requireWindow(windowId);
        if (kind == CLIP && !window.isInputOutput()) throw new BadMatch();

        int remaining = client.getRemainingRequestLength();
        if (remaining < 0 || (remaining & 7) != 0 ||
                remaining / 8 > MAX_RECTANGLES) throw new BadAlloc();

        ArrayList<Rect> source = new ArrayList<>(remaining / 8);
        while (client.getRemainingRequestLength() > 0) {
            int x = inputStream.readShort() + xOffset;
            int y = inputStream.readShort() + yOffset;
            int width = inputStream.readUnsignedShort();
            int height = inputStream.readUnsignedShort();
            if (width > 0 && height > 0) source.add(new Rect(x, y, width, height));
        }
        List<Rect> result = combineRegions(getClientRegion(window, kind), source, operation);
        storeRegion(window, kind, result);
    }

    private void shapeMask(XClient client, XInputStream inputStream)
            throws IOException, XRequestError {
        int operation = inputStream.readUnsignedByte();
        int kind = inputStream.readUnsignedByte();
        inputStream.skip(2);
        int windowId = inputStream.readInt();
        inputStream.readShort();
        inputStream.readShort();
        int pixmapId = inputStream.readInt();
        validateKind(kind);
        validateOperation(operation);

        Window window = requireWindow(windowId);
        if (kind == CLIP && !window.isInputOutput()) throw new BadMatch();

        if (pixmapId == 0) {
            removeRegion(window, kind);
        } else {
            Pixmap pixmap = xServer.pixmapManager.getPixmap(pixmapId);
            if (pixmap == null) throw new BadPixmap(pixmapId);
            // Bitmap-to-region conversion needs pixel readback from the NEX renderer.
            // Reject unsupported masks rather than silently installing a wrong region.
            throw new BadImplementation();
        }
    }

    private void shapeCombine(XClient client, XInputStream inputStream)
            throws IOException, XRequestError {
        int operation = inputStream.readUnsignedByte();
        int destinationKind = inputStream.readUnsignedByte();
        int sourceKind = inputStream.readUnsignedByte();
        inputStream.skip(1);
        int destinationId = inputStream.readInt();
        int xOffset = inputStream.readShort();
        int yOffset = inputStream.readShort();
        int sourceId = inputStream.readInt();
        validateKind(destinationKind);
        validateKind(sourceKind);
        validateOperation(operation);

        Window destination = requireWindow(destinationId);
        Window sourceWindow = requireWindow(sourceId);
        if ((destinationKind == CLIP && !destination.isInputOutput()) ||
                (sourceKind == CLIP && !sourceWindow.isInputOutput())) {
            throw new BadMatch();
        }
        ArrayList<Rect> source = offsetRegion(
                getClientRegion(sourceWindow, sourceKind), xOffset, yOffset);
        storeRegion(destination, destinationKind,
                combineRegions(getClientRegion(destination, destinationKind), source, operation));
    }

    private void shapeOffset(XClient client, XInputStream inputStream)
            throws IOException, XRequestError {
        int kind = inputStream.readUnsignedByte();
        inputStream.skip(3);
        int windowId = inputStream.readInt();
        int xOffset = inputStream.readShort();
        int yOffset = inputStream.readShort();
        validateKind(kind);

        Window window = requireWindow(windowId);
        if (kind == CLIP && !window.isInputOutput()) throw new BadMatch();
        storeRegion(window, kind, offsetRegion(getClientRegion(window, kind), xOffset, yOffset));
    }

    private void queryExtents(XClient client, XInputStream inputStream,
                              XOutputStream outputStream) throws IOException, XRequestError {
        Window window = requireWindow(inputStream.readInt());
        List<Rect> bounding = getClientRegion(window, BOUNDING);
        List<Rect> clip = getClientRegion(window, CLIP);
        int[] boundingExtents = extents(bounding);
        int[] clipExtents = extents(clip);

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writeByte(hasClientRegion(window, BOUNDING) ? 1 : 0);
            outputStream.writeByte(hasClientRegion(window, CLIP) ? 1 : 0);
            outputStream.writeShort(0);
            writeExtents(outputStream, boundingExtents);
            writeExtents(outputStream, clipExtents);
            outputStream.writeInt(0);
        }
    }

    private void selectInput(XClient client, XInputStream inputStream)
            throws IOException, XRequestError {
        int windowId = inputStream.readInt();
        int enable = inputStream.readUnsignedByte();
        inputStream.skip(3);
        Window window = requireWindow(windowId);
        if (enable > 1) throw new BadValue(enable);

        synchronized (selectedClients) {
            ArrayList<XClient> clients = selectedClients.get(windowId);
            if (enable == 1) {
                if (clients == null) {
                    clients = new ArrayList<>();
                    selectedClients.put(windowId, clients);
                }
                if (!clients.contains(client)) clients.add(client);
                trackClient(client);
            } else if (clients != null) {
                clients.remove(client);
                if (clients.isEmpty()) selectedClients.remove(windowId);
            }
        }
    }

    private void inputSelected(XClient client, XInputStream inputStream,
                               XOutputStream outputStream) throws IOException, XRequestError {
        int windowId = inputStream.readInt();
        requireWindow(windowId);
        boolean enabled = false;
        synchronized (selectedClients) {
            ArrayList<XClient> clients = selectedClients.get(windowId);
            enabled = clients != null && clients.contains(client);
        }
        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(enabled ? 1 : 0);
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(0);
            outputStream.writePad(24);
        }
    }

    private void getRectangles(XClient client, XInputStream inputStream,
                               XOutputStream outputStream) throws IOException, XRequestError {
        int windowId = inputStream.readInt();
        int kind = inputStream.readUnsignedByte();
        inputStream.skip(3);
        validateKind(kind);
        Window window = requireWindow(windowId);
        if (kind == CLIP && !window.isInputOutput()) throw new BadMatch();
        List<Rect> rectangles = sortedRegion(getClientRegion(window, kind));
        if (rectangles.size() > MAX_RECTANGLES) throw new BadAlloc();

        try (XStreamLock lock = outputStream.lock()) {
            outputStream.writeByte(RESPONSE_CODE_SUCCESS);
            outputStream.writeByte(3); // YXBanded order
            outputStream.writeShort(client.getSequenceNumber());
            outputStream.writeInt(rectangles.size() * 2);
            outputStream.writeInt(rectangles.size());
            outputStream.writePad(20);
            for (Rect rectangle : rectangles) {
                outputStream.writeShort(rectangle.x);
                outputStream.writeShort(rectangle.y);
                outputStream.writeShort(rectangle.width);
                outputStream.writeShort(rectangle.height);
            }
        }
    }

    private Window requireWindow(int windowId) throws BadWindow {
        Window window = xServer.windowManager.getWindow(windowId);
        if (window == null) throw new BadWindow(windowId);
        return window;
    }

    private static void validateKind(int kind) throws BadValue {
        if (kind < BOUNDING || kind > INPUT) throw new BadValue(kind);
    }

    private static void validateOperation(int operation) throws BadValue {
        if (operation < SET || operation > INVERT) throw new BadValue(operation);
    }

    private void trackClient(XClient client) {
        if (trackedClients.add(client)) {
            client.addOnDestroyListener(unused -> {
                synchronized (selectedClients) {
                    for (int i = selectedClients.size() - 1; i >= 0; i--) {
                        ArrayList<XClient> clients = selectedClients.valueAt(i);
                        clients.remove(client);
                        if (clients.isEmpty()) selectedClients.removeAt(i);
                    }
                    trackedClients.remove(client);
                }
            });
        }
    }

    private void storeRegion(Window window, int kind, List<Rect> region) throws XRequestError {
        if (region.size() > MAX_RECTANGLES) throw new BadAlloc();
        Map<Integer, List<Rect>> byKind = clientRegions.get(window.id);
        if (byKind == null) {
            byKind = new HashMap<>();
            clientRegions.put(window.id, byKind);
        }
        ArrayList<Rect> copy = new ArrayList<>(region);
        byKind.put(kind, copy);
        window.setTag(TAG_PREFIX + kind, encode(copy));
        notifyShapeChanged(window, kind, true);
        xServer.windowManager.triggerOnChangeWindowZOrder(window);
    }

    private void removeRegion(Window window, int kind) {
        Map<Integer, List<Rect>> byKind = clientRegions.get(window.id);
        if (byKind != null) {
            byKind.remove(kind);
            if (byKind.isEmpty()) clientRegions.remove(window.id);
        }
        window.removeTag(TAG_PREFIX + kind);
        notifyShapeChanged(window, kind, false);
        xServer.windowManager.triggerOnChangeWindowZOrder(window);
    }

    private boolean hasClientRegion(Window window, int kind) {
        Map<Integer, List<Rect>> byKind = clientRegions.get(window.id);
        return byKind != null && byKind.containsKey(kind);
    }

    private List<Rect> getClientRegion(Window window, int kind) {
        Map<Integer, List<Rect>> byKind = clientRegions.get(window.id);
        if (byKind != null && byKind.containsKey(kind)) {
            return new ArrayList<>(byKind.get(kind));
        }
        if (kind == INPUT && byKind != null && byKind.containsKey(BOUNDING)) {
            return new ArrayList<>(byKind.get(BOUNDING));
        }
        return defaultRegion(window, kind);
    }

    private static ArrayList<Rect> defaultRegion(Window window, int kind) {
        int border = window.getBorderWidth();
        if (kind == CLIP) {
            return new ArrayList<>(Collections.singletonList(
                    new Rect(0, 0, Math.max(0, window.getWidth()), Math.max(0, window.getHeight()))));
        }
        return new ArrayList<>(Collections.singletonList(
                new Rect(-border, -border,
                        Math.max(0, window.getWidth() + 2 * border),
                        Math.max(0, window.getHeight() + 2 * border))));
    }

    private static int[] encode(List<Rect> region) {
        int[] values = new int[region.size() * 4];
        for (int i = 0; i < region.size(); i++) {
            Rect rectangle = region.get(i);
            int offset = i * 4;
            values[offset] = rectangle.x;
            values[offset + 1] = rectangle.y;
            values[offset + 2] = rectangle.width;
            values[offset + 3] = rectangle.height;
        }
        return values;
    }

    private static List<Rect> decode(int[] values) {
        if (values == null) return null;
        ArrayList<Rect> result = new ArrayList<>(values.length / 4);
        for (int i = 0; i + 3 < values.length; i += 4) {
            if (values[i + 2] > 0 && values[i + 3] > 0) {
                result.add(new Rect(values[i], values[i + 1], values[i + 2], values[i + 3]));
            }
        }
        return result;
    }

    private void notifyShapeChanged(Window window, int kind, boolean shaped) {
        ArrayList<XClient> clients;
        synchronized (selectedClients) {
            ArrayList<XClient> registered = selectedClients.get(window.id);
            clients = registered == null ? new ArrayList<>() : new ArrayList<>(registered);
        }
        ShapeNotify event = new ShapeNotify(window.id, kind,
                extents(getClientRegion(window, kind)), shaped);
        for (XClient client : clients) client.sendEvent(event);
    }

    private static void writeExtents(XOutputStream outputStream, int[] extents)
            throws IOException {
        outputStream.writeShort(extents[0]);
        outputStream.writeShort(extents[1]);
        outputStream.writeShort(extents[2]);
        outputStream.writeShort(extents[3]);
    }

    private static int[] extents(List<Rect> region) {
        if (region.isEmpty()) return new int[] {0, 0, 0, 0};
        int left = Integer.MAX_VALUE;
        int top = Integer.MAX_VALUE;
        int right = Integer.MIN_VALUE;
        int bottom = Integer.MIN_VALUE;
        for (Rect rectangle : region) {
            left = Math.min(left, rectangle.x);
            top = Math.min(top, rectangle.y);
            right = Math.max(right, rectangle.right());
            bottom = Math.max(bottom, rectangle.bottom());
        }
        return new int[] {left, top, Math.max(0, right - left), Math.max(0, bottom - top)};
    }

    private static ArrayList<Rect> offsetRegion(List<Rect> region, int dx, int dy) {
        ArrayList<Rect> result = new ArrayList<>(region.size());
        for (Rect rectangle : region) {
            result.add(new Rect(rectangle.x + dx, rectangle.y + dy,
                    rectangle.width, rectangle.height));
        }
        return result;
    }

    private static List<Rect> sortedRegion(List<Rect> region) {
        ArrayList<Rect> result = new ArrayList<>(region);
        result.sort(Comparator.comparingInt((Rect value) -> value.y)
                .thenComparingInt(value -> value.x)
                .thenComparingInt(value -> value.height)
                .thenComparingInt(value -> value.width));
        return result;
    }

    private static List<Rect> combineRegions(List<Rect> destination, List<Rect> source,
                                             int operation) throws BadAlloc {
        if (operation == SET) return new ArrayList<>(source);
        TreeSet<Integer> xEdges = new TreeSet<>();
        TreeSet<Integer> yEdges = new TreeSet<>();
        for (Rect rectangle : destination) {
            xEdges.add(rectangle.x);
            xEdges.add(rectangle.right());
            yEdges.add(rectangle.y);
            yEdges.add(rectangle.bottom());
        }
        for (Rect rectangle : source) {
            xEdges.add(rectangle.x);
            xEdges.add(rectangle.right());
            yEdges.add(rectangle.y);
            yEdges.add(rectangle.bottom());
        }
        if (xEdges.size() < 2 || yEdges.size() < 2) return new ArrayList<>();

        ArrayList<Integer> xs = new ArrayList<>(xEdges);
        ArrayList<Integer> ys = new ArrayList<>(yEdges);
        long cells = (long)(xs.size() - 1) * (ys.size() - 1);
        if (cells > MAX_GRID_CELLS) throw new BadAlloc();

        ArrayList<Rect> output = new ArrayList<>();
        HashMap<Long, Rect> previousBand = new HashMap<>();
        for (int yi = 0; yi + 1 < ys.size(); yi++) {
            int y = ys.get(yi);
            int nextY = ys.get(yi + 1);
            HashMap<Long, Rect> currentBand = new HashMap<>();
            int runStart = -1;
            for (int xi = 0; xi + 1 < xs.size(); xi++) {
                int x = xs.get(xi);
                int nextX = xs.get(xi + 1);
                boolean inDestination = contains(destination, x, y);
                boolean inSource = contains(source, x, y);
                boolean include;
                switch (operation) {
                    case UNION: include = inDestination || inSource; break;
                    case INTERSECT: include = inDestination && inSource; break;
                    case SUBTRACT: include = inDestination && !inSource; break;
                    case INVERT: include = inSource && !inDestination; break;
                    default: throw new BadAlloc();
                }
                if (include && runStart < 0) runStart = x;
                if ((!include || xi + 2 == xs.size()) && runStart >= 0) {
                    int right = include && xi + 2 == xs.size() ? nextX : x;
                    long key = (((long)runStart) << 32) ^ (right - runStart);
                    Rect previous = previousBand.get(key);
                    if (previous != null && previous.bottom() == y) {
                        Rect extended = new Rect(previous.x, previous.y, previous.width,
                                previous.height + nextY - y);
                        int index = output.indexOf(previous);
                        if (index >= 0) output.set(index, extended);
                        currentBand.put(key, extended);
                    } else {
                        Rect created = new Rect(runStart, y, right - runStart, nextY - y);
                        output.add(created);
                        currentBand.put(key, created);
                    }
                    runStart = -1;
                }
            }
            previousBand = currentBand;
            if (output.size() > MAX_RECTANGLES) throw new BadAlloc();
        }
        return output;
    }

    private static boolean contains(List<Rect> region, int x, int y) {
        for (Rect rectangle : region) {
            if (x >= rectangle.x && x < rectangle.right() &&
                    y >= rectangle.y && y < rectangle.bottom()) return true;
        }
        return false;
    }

    /** Effective clip region used by the NEX GLES window renderer. */
    public static int[] getEffectiveClip(Window window) {
        try {
            List<Rect> clientClip = getTaggedOrDefault(window, CLIP);
            List<Rect> clientBounding = getTaggedOrDefault(window, BOUNDING);
            return encode(combineRegions(clientClip, clientBounding, INTERSECT));
        } catch (BadAlloc ignored) {
            return new int[0];
        }
    }

    /** Effective input region used by the X server's pointer hit testing. */
    public static boolean containsInput(Window window, int x, int y) {
        try {
            List<Rect> clientInput = getTaggedOrDefault(window, INPUT);
            List<Rect> clientBounding = getTaggedOrDefault(window, BOUNDING);
            List<Rect> defaultInput = defaultRegion(window, INPUT);
            List<Rect> effective = combineRegions(
                    combineRegions(clientInput, defaultInput, INTERSECT),
                    clientBounding, INTERSECT);
            return contains(effective, x, y);
        } catch (BadAlloc ignored) {
            return false;
        }
    }

    private static List<Rect> getTaggedOrDefault(Window window, int kind) {
        Object tagged = window.getTag(TAG_PREFIX + kind);
        if (tagged instanceof int[]) return decode((int[])tagged);
        if (kind == INPUT) {
            Object bounding = window.getTag(TAG_PREFIX + BOUNDING);
            if (bounding instanceof int[]) return decode((int[])bounding);
        }
        return defaultRegion(window, kind);
    }

    @Override
    public void onFreeResource(XResource resource) {
        if (resource instanceof Window) {
            int windowId = resource.id;
            clientRegions.remove(windowId);
            synchronized (selectedClients) {
                selectedClients.remove(windowId);
            }
        }
    }
}
