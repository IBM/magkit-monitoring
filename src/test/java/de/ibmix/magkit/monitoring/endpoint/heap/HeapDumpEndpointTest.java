package de.ibmix.magkit.monitoring.endpoint.heap;

/*-
 * #%L
 * IBM iX Magnolia Monitoring
 * %%
 * Copyright (C) 2025 IBM iX
 * %%
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 * #L%
 */

import com.sun.management.HotSpotDiagnosticMXBean;
import de.ibmix.magkit.monitoring.endpoint.MonitoringEndpointDefinition;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.MockedStatic;
import org.mockito.Mockito;
import org.mockito.invocation.InvocationOnMock;
import org.mockito.stubbing.Answer;
import org.mockito.stubbing.OngoingStubbing;

import javax.management.MBeanServer;
import java.io.File;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Unit tests for {@link HeapDumpEndpoint} covering normal execution, cleanup of older dumps, rejection of concurrent requests,
 * error handling and MXBean invocation logic.
 * The real heap dump operation is mocked to avoid generating large files during tests.
 * Every file a test creates in the dump directory is removed after the test, whether it passed or failed.
 * @author GitHub Copilot
 * @since 2025-11-12
 */
public class HeapDumpEndpointTest {

    private static final File DUMP_DIR = new File(HeapDumpEndpoint.FILE_LOCATION);
    private static final String OLD_DUMP = HeapDumpEndpoint.FILE_NAME + "-old" + HeapDumpEndpoint.FILE_EXTENSION;

    private final List<File> _fixtures = new ArrayList<>();
    private HeapDumpEndpoint _endpoint;

    /**
     * Creates the endpoint under test.
     */
    @BeforeEach
    public void setUp() {
        _endpoint = new HeapDumpEndpoint(Mockito.mock(MonitoringEndpointDefinition.class));
    }

    /**
     * Removes the fixtures and heap dumps of the test and the dump directory itself, if nothing else is left in it.
     */
    @AfterEach
    public void tearDown() {
        for (int i = _fixtures.size() - 1; i >= 0; i--) {
            _fixtures.get(i).delete();
        }
        deleteDumps();
        DUMP_DIR.delete();
    }

    /**
     * Verifies that getHeapDump returns a 200 OK response with an attached file whose name matches the expected pattern,
     * that the file is physically created in the dump directory and that only live objects are dumped.
     */
    @Test
    @DisplayName("Successful heap dump response contains file and header")
    public void testGetHeapDumpSuccess() {
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            Response response = _endpoint.getHeapDump();

            assertEquals(200, response.getStatus());
            assertEquals(MediaType.APPLICATION_OCTET_STREAM_TYPE, response.getMediaType());
            assertNotNull(response.getEntity());
            assertEquals(File.class, response.getEntity().getClass());
            File dumpFile = (File) response.getEntity();
            assertEquals(DUMP_DIR, dumpFile.getParentFile());
            assertTrue(dumpFile.getName().startsWith(HeapDumpEndpoint.FILE_NAME));
            assertTrue(dumpFile.getName().endsWith(HeapDumpEndpoint.FILE_EXTENSION));
            assertTrue(dumpFile.exists());
            assertEquals("attachment; filename=\"" + dumpFile.getName() + "\"", response.getHeaderString("Content-Disposition"));
            heapDumpMock.verify(() -> HeapDumpEndpoint.dumpHeap(dumpFile.getPath(), true));
        }
    }

    /**
     * Verifies that the dump directory is created when it does not exist yet.
     * Skipped when the directory holds files that do not belong to the tests and therefore cannot be removed.
     */
    @Test
    @DisplayName("Missing dump directory is created")
    public void testGetHeapDumpCreatesMissingDirectory() {
        deleteDumps();
        assumeTrue(!DUMP_DIR.exists() || DUMP_DIR.delete());
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            Response response = _endpoint.getHeapDump();

            assertEquals(200, response.getStatus());
            assertTrue(DUMP_DIR.isDirectory());
            assertTrue(((File) response.getEntity()).exists());
        }
    }

    /**
     * Verifies that all dumps left over from earlier requests are removed, so the dump directory does not grow with every call.
     * @throws IOException if a fixture cannot be created
     */
    @Test
    @DisplayName("Older heap dumps are removed before a new one is written")
    public void testGetHeapDumpRemovesOlderDumps() throws IOException {
        File oldDump = createFile(OLD_DUMP);
        File olderDump = createFile(HeapDumpEndpoint.FILE_NAME + HeapDumpEndpoint.FILE_EXTENSION);
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            File dumpFile = (File) _endpoint.getHeapDump().getEntity();

            assertFalse(oldDump.exists());
            assertFalse(olderDump.exists());
            assertTrue(dumpFile.exists());
            assertEquals(1, listDumps().length);
        }
    }

    /**
     * Verifies that only files with the prefix and the extension of a heap dump are removed.
     * Files that match just one of them or none stay untouched.
     * @throws IOException if a fixture cannot be created
     */
    @Test
    @DisplayName("Files that are no heap dumps are kept")
    public void testGetHeapDumpKeepsUnrelatedFiles() throws IOException {
        File unrelated = createFile("keep-me.txt");
        File prefixOnly = createFile(HeapDumpEndpoint.FILE_NAME + "-keep-me.txt");
        File extensionOnly = createFile("keep-me" + HeapDumpEndpoint.FILE_EXTENSION);
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            _endpoint.getHeapDump();

            assertTrue(unrelated.exists());
            assertTrue(prefixOnly.exists());
            assertTrue(extensionOnly.exists());
        }
    }

    /**
     * Verifies that an old dump which cannot be deleted does not prevent the new heap dump.
     * A non-empty directory with the name of a heap dump serves as the entry that cannot be deleted.
     * @throws IOException if a fixture cannot be created
     */
    @Test
    @DisplayName("Old heap dump that cannot be deleted does not prevent the new one")
    public void testGetHeapDumpContinuesWhenOldDumpCannotBeDeleted() throws IOException {
        File undeletable = createDirectory(OLD_DUMP);
        createFile(OLD_DUMP + "/content.txt");
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            Response response = _endpoint.getHeapDump();

            assertEquals(200, response.getStatus());
            assertTrue(((File) response.getEntity()).exists());
            assertTrue(undeletable.exists());
        }
    }

    /**
     * Verifies that an IOException thrown by dumpHeap is logged (not asserted) and the response is still constructed
     * with a file reference (not existing physically) and correct headers.
     */
    @Test
    @DisplayName("IOException during heap dump still returns response")
    public void testGetHeapDumpIOException() {
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(failWith(new IOException("failure")))) {
            Response response = _endpoint.getHeapDump();

            assertEquals(200, response.getStatus());
            assertEquals(MediaType.APPLICATION_OCTET_STREAM_TYPE, response.getMediaType());
            assertNotNull(response.getEntity());
            assertEquals(File.class, response.getEntity().getClass());
            File dumpFile = (File) response.getEntity();
            assertTrue(dumpFile.getName().startsWith(HeapDumpEndpoint.FILE_NAME));
            assertTrue(dumpFile.getName().endsWith(HeapDumpEndpoint.FILE_EXTENSION));
            assertFalse(dumpFile.exists());
            assertEquals("attachment; filename=\"" + dumpFile.getName() + "\"", response.getHeaderString("Content-Disposition"));
        }
    }

    /**
     * Verifies that a request arriving while a heap dump is being written is rejected with 409,
     * neither writes a dump of its own nor removes the dump in progress.
     */
    @Test
    @DisplayName("A second request during a running heap dump is rejected with 409")
    public void testGetHeapDumpRejectsConcurrentRequest() {
        AtomicReference<Response> concurrent = new AtomicReference<>();
        Answer<Object> writeDumpWithConcurrentRequest = invocation -> {
            writeDump(invocation);
            concurrent.set(_endpoint.getHeapDump());
            return null;
        };
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(writeDumpWithConcurrentRequest)) {
            Response response = _endpoint.getHeapDump();

            assertEquals(200, response.getStatus());
            assertTrue(((File) response.getEntity()).exists());
            Response rejected = concurrent.get();
            assertNotNull(rejected);
            assertEquals(409, rejected.getStatus());
            assertEquals(MediaType.TEXT_PLAIN_TYPE, rejected.getMediaType());
            assertEquals("Another heap dump is in progress.", rejected.getEntity());
            assertNull(rejected.getHeaderString("Content-Disposition"));
            heapDumpMock.verify(() -> HeapDumpEndpoint.dumpHeap(Mockito.anyString(), Mockito.anyBoolean()), Mockito.times(1));
        }
    }

    /**
     * Verifies that the endpoint accepts the next request after a heap dump has been written.
     */
    @Test
    @DisplayName("Next request after a finished heap dump is accepted")
    public void testGetHeapDumpAcceptsRequestAfterFinishedDump() {
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(HeapDumpEndpointTest::writeDump)) {
            assertEquals(200, _endpoint.getHeapDump().getStatus());

            Response next = _endpoint.getHeapDump();

            assertEquals(200, next.getStatus());
            assertTrue(((File) next.getEntity()).exists());
            assertEquals(1, listDumps().length);
        }
    }

    /**
     * Verifies that a heap dump which failed with an IOException does not block the endpoint for the following requests.
     */
    @Test
    @DisplayName("Next request after an IOException is accepted")
    public void testGetHeapDumpAcceptsRequestAfterIOException() {
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(failWith(new IOException("failure")), HeapDumpEndpointTest::writeDump)) {
            assertFalse(((File) _endpoint.getHeapDump().getEntity()).exists());

            Response next = _endpoint.getHeapDump();

            assertEquals(200, next.getStatus());
            assertTrue(((File) next.getEntity()).exists());
        }
    }

    /**
     * Verifies that an unchecked exception of dumpHeap is passed on to the caller and does not block the endpoint for the following requests.
     */
    @Test
    @DisplayName("Next request after an unchecked exception is accepted")
    public void testGetHeapDumpAcceptsRequestAfterRuntimeException() {
        try (MockedStatic<HeapDumpEndpoint> heapDumpMock = mockDumpHeap(failWith(new IllegalStateException("failure")), HeapDumpEndpointTest::writeDump)) {
            assertThrows(IllegalStateException.class, () -> _endpoint.getHeapDump());

            Response next = _endpoint.getHeapDump();

            assertEquals(200, next.getStatus());
            assertTrue(((File) next.getEntity()).exists());
        }
    }

    /**
     * Verifies that the static dumpHeap method creates and uses a HotSpotDiagnosticMXBean via ManagementFactory and
     * delegates the call with provided parameters.
     * @throws IOException never, the MXBean is mocked
     */
    @Test
    @DisplayName("dumpHeap delegates to HotSpotDiagnosticMXBean")
    public void testDumpHeapInvokesHotSpotMxBean() throws IOException {
        assertDumpHeapDelegatesToHotSpotMxBean("target/test-heap-dump.hprof", true);
    }

    /**
     * Verifies delegation to MXBean with live=false flag.
     * @throws IOException never, the MXBean is mocked
     */
    @Test
    @DisplayName("dumpHeap delegates with live=false")
    public void testDumpHeapInvokesHotSpotMxBeanLiveFalse() throws IOException {
        assertDumpHeapDelegatesToHotSpotMxBean("target/test-heap-dump-live-false.hprof", false);
    }

    /**
     * Calls the real dumpHeap method with a mocked ManagementFactory and verifies the delegation to the HotSpotDiagnosticMXBean.
     * @param path the dump file path to pass on
     * @param live the live flag to pass on
     * @throws IOException never, the MXBean is mocked
     */
    private static void assertDumpHeapDelegatesToHotSpotMxBean(String path, boolean live) throws IOException {
        MBeanServer mbeanServer = Mockito.mock(MBeanServer.class);
        HotSpotDiagnosticMXBean hotSpotBean = Mockito.mock(HotSpotDiagnosticMXBean.class);
        try (MockedStatic<ManagementFactory> managementFactoryMock = Mockito.mockStatic(ManagementFactory.class)) {
            managementFactoryMock.when(ManagementFactory::getPlatformMBeanServer).thenReturn(mbeanServer);
            managementFactoryMock.when(() -> ManagementFactory.newPlatformMXBeanProxy(mbeanServer,
                "com.sun.management:type=HotSpotDiagnostic", HotSpotDiagnosticMXBean.class)).thenReturn(hotSpotBean);

            HeapDumpEndpoint.dumpHeap(path, live);

            Mockito.verify(hotSpotBean).dumpHeap(path, live);
        }
    }

    /**
     * Replaces the static dumpHeap method by the given answers. The last answer is used for all further invocations.
     * @param answers the behaviour of dumpHeap for consecutive invocations
     * @return the static mock, to be closed by the caller
     */
    @SafeVarargs
    private static MockedStatic<HeapDumpEndpoint> mockDumpHeap(Answer<Object>... answers) {
        MockedStatic<HeapDumpEndpoint> heapDumpMock = Mockito.mockStatic(HeapDumpEndpoint.class);
        OngoingStubbing<Object> stubbing = heapDumpMock.when(() -> HeapDumpEndpoint.dumpHeap(Mockito.anyString(), Mockito.anyBoolean()));
        for (Answer<Object> answer : answers) {
            stubbing = stubbing.thenAnswer(answer);
        }
        return heapDumpMock;
    }

    /**
     * Answer for the mocked dumpHeap method that writes an empty dump file. Like the real method it fails, if the file exists already.
     * @param invocation the dumpHeap invocation
     * @return always null
     * @throws IOException if the file cannot be created
     */
    private static Object writeDump(InvocationOnMock invocation) throws IOException {
        Files.createFile(Paths.get((String) invocation.getArgument(0)));
        return null;
    }

    /**
     * Answer for the mocked dumpHeap method that fails with the given exception.
     * @param failure the exception to throw
     * @return the answer
     */
    private static Answer<Object> failWith(Throwable failure) {
        return invocation -> {
            throw failure;
        };
    }

    /**
     * Creates an empty file in the dump directory and registers it for removal after the test. A leftover of an aborted run is replaced.
     * @param name the file name, relative to the dump directory
     * @return the created file
     * @throws IOException if the file cannot be created
     */
    private File createFile(String name) throws IOException {
        File file = new File(DUMP_DIR, name);
        Files.createDirectories(file.getParentFile().toPath());
        Files.deleteIfExists(file.toPath());
        Files.createFile(file.toPath());
        _fixtures.add(file);
        return file;
    }

    /**
     * Creates a directory in the dump directory and registers it for removal after the test.
     * @param name the directory name, relative to the dump directory
     * @return the created directory
     * @throws IOException if the directory cannot be created
     */
    private File createDirectory(String name) throws IOException {
        File directory = new File(DUMP_DIR, name);
        Files.createDirectories(directory.toPath());
        _fixtures.add(directory);
        return directory;
    }

    /**
     * Lists the entries of the dump directory that are named like a heap dump.
     * @return the heap dumps, empty if there are none or the directory does not exist
     */
    private static File[] listDumps() {
        File[] dumps = DUMP_DIR.listFiles((dir, name) -> name.startsWith(HeapDumpEndpoint.FILE_NAME) && name.endsWith(HeapDumpEndpoint.FILE_EXTENSION));
        return dumps != null ? dumps : new File[0];
    }

    /**
     * Removes all heap dumps from the dump directory.
     */
    private static void deleteDumps() {
        for (File dump : listDumps()) {
            dump.delete();
        }
    }
}
