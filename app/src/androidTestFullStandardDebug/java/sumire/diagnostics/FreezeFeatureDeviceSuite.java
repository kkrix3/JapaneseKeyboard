package sumire.diagnostics;

import org.junit.runner.RunWith;
import org.junit.runners.Suite;
import com.kazumaproject.markdownhelperkeyboard.SumireInputLifecycleDeviceTest;

/** One instrumentation selector keeps each class in the Feature device regression run. */
@RunWith(Suite.class)
@Suite.SuiteClasses({FreezeProbeDeviceTest.class, FreezeExportDeviceTest.class, SumireInputLifecycleDeviceTest.class})
public final class FreezeFeatureDeviceSuite {}
