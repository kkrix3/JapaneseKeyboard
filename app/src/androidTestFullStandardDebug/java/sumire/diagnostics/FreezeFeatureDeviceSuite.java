package sumire.diagnostics;

import com.kazumaproject.markdownhelperkeyboard.ime_service.ImeEmojiStartupDeviceTest;
import org.junit.runner.RunWith;
import org.junit.runners.Suite;
import com.kazumaproject.markdownhelperkeyboard.SumireInputLifecycleDeviceTest;

/** One instrumentation selector keeps each class in the Feature device regression run. */
@RunWith(Suite.class)
@Suite.SuiteClasses({ImeEmojiStartupDeviceTest.class, FreezeProbeDeviceTest.class, FreezeExportDeviceTest.class, SumireInputLifecycleDeviceTest.class})
public final class FreezeFeatureDeviceSuite {}
