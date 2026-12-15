# JDK methods without a model that return unknown objects

The JDK methods that the analysis calls in the nine projects of the Qualitas corpus that complete with 60 minutes
(axion-1.0-M2, batik-1.7, freemind-1.0.1, jasml-0.10, javacc-5.0, javacc-8.1.0, proguard-4.9, xerces-2.10.0,
xerces-2.12.2; see the results of 2026-12-15 in [`QualitasCallGraphs.md`](QualitasCallGraphs.md)) and whose result is
an unknown object: their return type is a reference type other than `String` (an unmodeled method that returns a
`String` returns a computed string). The list is recorded by `QualitasCallGraphs` (`<project>.unmodeled.tsv`, all
rounds) at commit `d8a6612` with the default switches; it only contains methods that these projects call, not all
unmodeled methods of the JDK.

*Call sites* is the number of distinct call sites (summed over the projects) at which the analysis called the method.

## Methods without a model or summary (165)

Calls that the analysis resolves to a JDK method that has neither a model nor a summary
(`AbstractInterpreter.Instance.libraryModel`). A model or summary for one of these methods makes its result known.

| Call sites | Method | Projects |
|---|---|---|
| 58 | `java.awt.geom.AffineTransform: java.awt.Shape createTransformedShape(java.awt.Shape)` | batik |
| 53 | `java.security.AccessController: java.lang.Object doPrivileged(java.security.PrivilegedAction)` | batik, xerces2.10, xerces2.12 |
| 40 | `java.awt.image.ColorModel: java.awt.color.ColorSpace getColorSpace()` | batik |
| 39 | `java.awt.geom.RectangularShape: java.lang.Object clone()` | batik |
| 37 | `java.awt.image.renderable.RenderContext: java.awt.geom.AffineTransform getTransform()` | batik |
| 35 | `java.awt.color.ColorSpace: java.awt.color.ColorSpace getInstance(int)` | batik |
| 33 | `java.awt.image.renderable.RenderContext: java.awt.RenderingHints getRenderingHints()` | batik |
| 33 | `java.awt.image.renderable.RenderContext: java.awt.Shape getAreaOfInterest()` | batik |
| 26 | `java.util.Locale: java.util.Locale getDefault()` | batik, freemind, xerces2.10, xerces2.12 |
| 25 | `java.awt.geom.Path2D$Float: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 23 | `java.lang.ClassLoader: java.lang.Class loadClass(java.lang.String)` | axion, batik, freemind, xerces2.10, xerces2.12 |
| 22 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform createInverse()` | batik |
| 21 | `java.awt.Rectangle: java.awt.Rectangle intersection(java.awt.Rectangle)` | batik |
| 20 | `java.awt.image.BufferedImage: java.awt.image.WritableRaster getRaster()` | batik |
| 19 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform getTranslateInstance(double,double)` | batik |
| 18 | `java.awt.Cursor: java.awt.Cursor getPredefinedCursor(int)` | batik |
| 17 | `java.util.ResourceBundle: java.util.ResourceBundle getBundle(java.lang.String,java.util.Locale)` | batik, xerces2.10, xerces2.12 |
| 16 | `javax.swing.KeyStroke: javax.swing.KeyStroke getKeyStroke(java.lang.String)` | freemind |
| 15 | `java.awt.image.PackedColorModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 14 | `java.awt.geom.Rectangle2D$Float: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 14 | `org.xml.sax.InputSource: java.io.InputStream getByteStream()` | batik, xerces2.10, xerces2.12 |
| 13 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform getScaleInstance(double,double)` | batik |
| 13 | `java.awt.image.BufferedImage: java.awt.image.ColorModel getColorModel()` | batik |
| 12 | `java.awt.geom.AffineTransform: java.lang.Object clone()` | batik |
| 12 | `java.awt.geom.Rectangle2D$Double: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 12 | `java.text.AttributedString: java.text.AttributedCharacterIterator getIterator()` | batik |
| 11 | `java.nio.file.Paths: java.nio.file.Path get(java.lang.String,java.lang.String[])` | axion, batik, freemind, jasml, javacc5, javacc8, proguard4, xerces2.10, xerces2.12 |
| 10 | `org.xml.sax.InputSource: java.io.Reader getCharacterStream()` | batik, xerces2.10, xerces2.12 |
| 9 | `java.awt.Toolkit: java.awt.Toolkit getDefaultToolkit()` | batik, freemind |
| 9 | `java.awt.geom.RectangularShape: java.awt.Rectangle getBounds()` | batik |
| 9 | `java.awt.image.Raster: java.awt.image.WritableRaster createWritableRaster(java.awt.image.SampleModel,java.awt.Point)` | batik |
| 9 | `java.lang.ExceptionInInitializerError: java.lang.Throwable getCause()` | axion, batik, jasml, javacc5, proguard4, xerces2.10 |
| 9 | `java.net.URL: java.io.InputStream openStream()` | batik, freemind |
| 9 | `java.nio.file.Files: java.util.stream.Stream walk(java.nio.file.Path,java.nio.file.FileVisitOption[])` | axion, batik, jasml, javacc5, javacc8, proguard4, xerces2.10, xerces2.12 |
| 9 | `javax.swing.JFrame: java.awt.Container getContentPane()` | freemind |
| 8 | `java.awt.Container: java.awt.Component add(java.awt.Component)` | freemind |
| 8 | `java.awt.geom.AffineTransform: java.awt.geom.Point2D transform(java.awt.geom.Point2D,java.awt.geom.Point2D)` | batik |
| 8 | `java.awt.geom.Area: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 8 | `org.xml.sax.SAXException: java.lang.Exception getException()` | batik, xerces2.12 |
| 7 | `java.awt.image.BufferedImage: java.awt.Graphics2D createGraphics()` | batik |
| 7 | `java.awt.image.BufferedImage: java.awt.image.SampleModel getSampleModel()` | batik |
| 7 | `java.awt.image.DirectColorModel: java.awt.image.WritableRaster createCompatibleWritableRaster(int,int)` | batik |
| 7 | `java.awt.image.SinglePixelPackedSampleModel: int[] getBitMasks()` | batik |
| 7 | `java.lang.Thread: java.lang.Thread currentThread()` | axion, batik |
| 6 | `java.awt.geom.Ellipse2D$Float: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 6 | `java.awt.geom.Line2D$Float: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 6 | `java.awt.geom.Point2D: java.lang.Object clone()` | batik |
| 6 | `java.awt.geom.RoundRectangle2D$Float: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 6 | `java.lang.String: byte[] getBytes(java.lang.String)` | batik, xerces2.10, xerces2.12 |
| 6 | `java.net.URL: java.net.URLConnection openConnection()` | batik, freemind, xerces2.12 |
| 5 | `java.awt.Rectangle: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 5 | `java.awt.image.ComponentColorModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 5 | `java.awt.image.ComponentColorModel: java.awt.image.WritableRaster createCompatibleWritableRaster(int,int)` | batik |
| 5 | `java.awt.image.Raster: java.awt.image.WritableRaster createWritableRaster(java.awt.image.SampleModel,java.awt.image.DataBuffer,java.awt.Point)` | batik |
| 5 | `java.nio.file.Files: java.nio.file.Path createTempDirectory(java.lang.String,java.nio.file.attribute.FileAttribute[])` | axion, batik, javacc5, javacc8, proguard4 |
| 5 | `java.util.regex.Pattern: java.util.regex.Pattern compile(java.lang.String)` | freemind |
| 4 | `java.awt.BasicStroke: java.awt.Shape createStrokedShape(java.awt.Shape)` | batik |
| 4 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform getShearInstance(double,double)` | batik |
| 4 | `java.awt.geom.Path2D$Float: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 4 | `java.awt.image.BandCombineOp: java.awt.image.WritableRaster filter(java.awt.image.Raster,java.awt.image.WritableRaster)` | batik |
| 4 | `java.awt.image.ColorConvertOp: java.awt.image.BufferedImage filter(java.awt.image.BufferedImage,java.awt.image.BufferedImage)` | batik |
| 4 | `java.awt.image.ColorModel: int[] getComponentSize()` | batik |
| 4 | `java.awt.image.PixelInterleavedSampleModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 4 | `java.awt.image.SinglePixelPackedSampleModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 4 | `java.awt.image.renderable.RenderContext: java.lang.Object clone()` | batik |
| 4 | `java.lang.ClassLoader: java.io.InputStream getSystemResourceAsStream(java.lang.String)` | axion, batik, jasml |
| 4 | `java.security.AccessController: java.lang.Object doPrivileged(java.security.PrivilegedExceptionAction)` | batik, xerces2.10, xerces2.12 |
| 4 | `java.security.PrivilegedActionException: java.lang.Exception getException()` | batik, xerces2.10, xerces2.12 |
| 4 | `java.util.Calendar: java.util.Calendar getInstance()` | batik |
| 4 | `java.util.logging.Logger: java.util.logging.Logger getLogger(java.lang.String)` | freemind |
| 3 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform getRotateInstance(double,double,double)` | batik |
| 3 | `java.awt.image.BufferedImage: java.awt.image.Raster getData()` | batik |
| 3 | `java.awt.image.BufferedImage: java.awt.image.Raster getData(java.awt.Rectangle)` | batik |
| 3 | `java.awt.image.BufferedImage: java.lang.Object getProperty(java.lang.String)` | batik |
| 3 | `java.io.RandomAccessFile: java.io.FileDescriptor getFD()` | axion |
| 3 | `java.lang.System: java.util.Properties getProperties()` | javacc5, javacc8, proguard4 |
| 3 | `java.nio.file.Files: byte[] readAllBytes(java.nio.file.Path)` | axion, xerces2.10, xerces2.12 |
| 3 | `java.security.DigestOutputStream: java.security.MessageDigest getMessageDigest()` | javacc5, javacc8 |
| 3 | `java.security.MessageDigest: java.security.MessageDigest getInstance(java.lang.String)` | javacc5, javacc8 |
| 3 | `java.util.Properties: java.util.Enumeration propertyNames()` | axion, batik |
| 3 | `java.util.ResourceBundle: java.util.ResourceBundle getBundle(java.lang.String)` | xerces2.10, xerces2.12 |
| 3 | `javax.swing.AbstractButton: javax.swing.Icon getIcon()` | freemind |
| 3 | `javax.swing.event.EventListenerList: java.lang.Object[] getListenerList()` | batik |
| 3 | `org.xml.sax.SAXException: java.lang.Throwable getCause()` | jasml, xerces2.10, xerces2.12 |
| 2 | `java.awt.AlphaComposite: java.awt.AlphaComposite getInstance(int,float)` | batik |
| 2 | `java.awt.GraphicsEnvironment: java.awt.GraphicsEnvironment getLocalGraphicsEnvironment()` | batik, freemind |
| 2 | `java.awt.Rectangle: java.awt.Rectangle getBounds()` | batik |
| 2 | `java.awt.font.GlyphMetrics: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 2 | `java.awt.geom.AffineTransform: java.awt.geom.AffineTransform getRotateInstance(double)` | batik |
| 2 | `java.awt.geom.Area: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.geom.Ellipse2D: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.geom.Line2D: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.geom.Rectangle2D: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.geom.RoundRectangle2D: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.image.ConvolveOp: java.awt.image.BufferedImage filter(java.awt.image.BufferedImage,java.awt.image.BufferedImage)` | batik |
| 2 | `java.awt.image.ConvolveOp: java.awt.image.WritableRaster filter(java.awt.image.Raster,java.awt.image.WritableRaster)` | batik |
| 2 | `java.awt.image.PackedColorModel: int[] getMasks()` | batik |
| 2 | `java.awt.image.Raster: java.awt.image.WritableRaster createBandedRaster(int,int,int,int,java.awt.Point)` | batik |
| 2 | `java.awt.image.Raster: java.awt.image.WritableRaster createBandedRaster(java.awt.image.DataBuffer,int,int,int,int[],int[],java.awt.Point)` | batik |
| 2 | `java.io.File: java.lang.String[] list(java.io.FilenameFilter)` | axion |
| 2 | `java.io.PrintWriter: java.io.PrintWriter append(java.lang.CharSequence)` | javacc8 |
| 2 | `java.lang.ClassNotFoundException: java.lang.Throwable getCause()` | batik |
| 2 | `java.lang.ref.ReferenceQueue: java.lang.ref.Reference poll()` | batik |
| 2 | `java.net.InetAddress: java.net.InetAddress getByName(java.lang.String)` | freemind |
| 2 | `java.net.Socket: java.io.InputStream getInputStream()` | freemind |
| 2 | `java.util.BitSet: long[] toLongArray()` | javacc8 |
| 2 | `java.util.ResourceBundle: java.util.ResourceBundle getBundle(java.lang.String,java.util.Locale,java.lang.ClassLoader)` | batik |
| 2 | `java.util.jar.Manifest: java.util.jar.Attributes getMainAttributes()` | batik |
| 2 | `javax.swing.AbstractAction: java.lang.Object getValue(java.lang.String)` | freemind |
| 2 | `javax.swing.AbstractButton: javax.swing.ButtonModel getModel()` | freemind |
| 2 | `javax.swing.ImageIcon: java.awt.Image getImage()` | freemind |
| 2 | `javax.swing.JComponent: java.awt.Dimension getPreferredSize()` | freemind |
| 2 | `javax.swing.JMenu: javax.swing.JMenuItem add(javax.swing.JMenuItem)` | freemind |
| 2 | `javax.xml.stream.XMLStreamException: java.lang.Throwable getNestedException()` | xerces2.12 |
| 2 | `javax.xml.stream.XMLStreamException: javax.xml.stream.Location getLocation()` | xerces2.12 |
| 1 | `java.awt.Component: java.awt.GraphicsConfiguration getGraphicsConfiguration()` | freemind |
| 1 | `java.awt.Container: java.awt.Component add(java.awt.Component,int)` | freemind |
| 1 | `java.awt.Container: java.awt.Component getComponent(int)` | freemind |
| 1 | `java.awt.Font: java.awt.Font createFont(int,java.io.InputStream)` | batik |
| 1 | `java.awt.Font: java.awt.font.GlyphVector createGlyphVector(java.awt.font.FontRenderContext,java.lang.String)` | batik |
| 1 | `java.awt.Font: java.awt.font.GlyphVector createGlyphVector(java.awt.font.FontRenderContext,java.text.CharacterIterator)` | batik |
| 1 | `java.awt.Font: java.awt.font.LineMetrics getLineMetrics(java.lang.String,java.awt.font.FontRenderContext)` | batik |
| 1 | `java.awt.Font: java.awt.font.LineMetrics getLineMetrics(java.text.CharacterIterator,int,int,java.awt.font.FontRenderContext)` | batik |
| 1 | `java.awt.KeyboardFocusManager: java.awt.KeyboardFocusManager getCurrentKeyboardFocusManager()` | freemind |
| 1 | `java.awt.color.ICC_ColorSpace: float[] toCIEXYZ(float[])` | batik |
| 1 | `java.awt.color.ICC_ColorSpace: float[] toRGB(float[])` | batik |
| 1 | `java.awt.color.ICC_Profile: java.awt.color.ICC_Profile getInstance(int)` | batik |
| 1 | `java.awt.color.ICC_Profile: java.awt.color.ICC_Profile getInstance(java.io.InputStream)` | batik |
| 1 | `java.awt.geom.Rectangle2D$Double: java.awt.geom.Rectangle2D createIntersection(java.awt.geom.Rectangle2D)` | batik |
| 1 | `java.awt.image.AffineTransformOp: java.awt.image.BufferedImage filter(java.awt.image.BufferedImage,java.awt.image.BufferedImage)` | batik |
| 1 | `java.awt.image.BufferedImage: java.awt.image.BufferedImage getSubimage(int,int,int,int)` | batik |
| 1 | `java.awt.image.BufferedImage: java.awt.image.WritableRaster copyData(java.awt.image.WritableRaster)` | batik |
| 1 | `java.awt.image.ComponentColorModel: java.awt.image.ColorModel coerceData(java.awt.image.WritableRaster,boolean)` | batik |
| 1 | `java.awt.image.ConvolveOp: java.awt.image.Kernel getKernel()` | batik |
| 1 | `java.awt.image.DirectColorModel: java.awt.image.ColorModel coerceData(java.awt.image.WritableRaster,boolean)` | batik |
| 1 | `java.awt.image.Kernel: float[] getKernelData(float[])` | batik |
| 1 | `java.awt.image.LookupOp: java.awt.image.WritableRaster filter(java.awt.image.Raster,java.awt.image.WritableRaster)` | batik |
| 1 | `java.lang.Character$UnicodeBlock: java.lang.Character$UnicodeBlock of(char)` | batik |
| 1 | `java.lang.ClassLoader: java.net.URL getSystemResource(java.lang.String)` | freemind |
| 1 | `java.lang.ClassNotFoundException: java.lang.Throwable getException()` | batik |
| 1 | `java.lang.StringBuffer: java.lang.StringBuffer append(java.lang.StringBuffer)` | javacc8 |
| 1 | `java.lang.StringBuffer: java.lang.StringBuffer reverse()` | batik |
| 1 | `java.lang.ref.ReferenceQueue: java.lang.ref.Reference remove()` | batik |
| 1 | `java.net.ServerSocket: java.net.Socket accept()` | freemind |
| 1 | `java.net.Socket: java.io.OutputStream getOutputStream()` | freemind |
| 1 | `java.net.URLClassLoader: java.net.URL findResource(java.lang.String)` | batik |
| 1 | `java.nio.file.Files: java.nio.file.Path createTempFile(java.lang.String,java.lang.String,java.nio.file.attribute.FileAttribute[])` | jasml |
| 1 | `java.text.MessageFormat: java.lang.StringBuffer format(java.lang.Object[],java.lang.StringBuffer,java.text.FieldPosition)` | batik |
| 1 | `java.util.Calendar: java.util.Calendar getInstance(java.util.TimeZone)` | batik |
| 1 | `java.util.Collections: java.util.Enumeration enumeration(java.util.Collection)` | xerces2.12 |
| 1 | `java.util.Collections: java.util.List nCopies(int,java.lang.Object)` | javacc5 |
| 1 | `java.util.EventObject: java.lang.Object getSource()` | batik |
| 1 | `java.util.regex.Pattern: java.util.regex.Pattern compile(java.lang.String,int)` | javacc8 |
| 1 | `java.util.zip.ZipInputStream: java.util.zip.ZipEntry getNextEntry()` | proguard4 |
| 1 | `javax.swing.AbstractButton: javax.swing.Action getAction()` | freemind |
| 1 | `javax.swing.Box: java.awt.Component createHorizontalGlue()` | freemind |
| 1 | `javax.swing.JComboBox: javax.swing.ComboBoxModel getModel()` | freemind |
| 1 | `javax.swing.JFrame: javax.swing.JRootPane getRootPane()` | freemind |
| 1 | `javax.swing.JMenu: java.awt.Component[] getMenuComponents()` | freemind |
| 1 | `javax.swing.JPopupMenu: javax.swing.JMenuItem add(javax.swing.JMenuItem)` | freemind |
| 1 | `javax.swing.JToolBar: javax.swing.JButton add(javax.swing.Action)` | freemind |
| 1 | `javax.swing.KeyStroke: javax.swing.KeyStroke getKeyStroke(int,int)` | freemind |
| 1 | `javax.swing.UIManager: java.lang.Object get(java.lang.Object)` | freemind |
| 1 | `org.xml.sax.helpers.NamespaceSupport: java.lang.String[] processName(java.lang.String,java.lang.String[],boolean)` | batik |
| 1 | `org.xml.sax.helpers.NamespaceSupport: java.util.Enumeration getDeclaredPrefixes()` | batik |

## Methods called only on unknown receivers (218)

Methods of JDK classes and interfaces that the analysis only calls on unknown objects, without a summary
(`unknownLibraryCall`): the result is unknown because the receiver is. A summary of the interface method, or knowing
the receiver, makes the result known; most receivers come from the methods above or from reflection (see the
false-negative boundary in [`QualitasCallGraphs.md`](QualitasCallGraphs.md)).

| Call sites | Method | Projects |
|---|---|---|
| 85 | `org.w3c.dom.Node: org.w3c.dom.Node getNextSibling()` | batik, xerces2.12 |
| 63 | `org.w3c.dom.Node: org.w3c.dom.Document getOwnerDocument()` | batik, xerces2.12 |
| 62 | `org.w3c.dom.Node: org.w3c.dom.Node getFirstChild()` | batik, jasml, xerces2.12 |
| 56 | `java.awt.image.Raster: java.awt.image.SampleModel getSampleModel()` | batik |
| 54 | `java.awt.image.Raster: java.awt.image.DataBuffer getDataBuffer()` | batik |
| 54 | `org.w3c.dom.Node: org.w3c.dom.Node getParentNode()` | batik, xerces2.12 |
| 53 | `org.w3c.dom.events.Event: org.w3c.dom.events.EventTarget getTarget()` | batik |
| 52 | `java.awt.Shape: java.awt.geom.Rectangle2D getBounds2D()` | batik |
| 47 | `java.awt.image.RenderedImage: java.awt.image.ColorModel getColorModel()` | batik |
| 42 | `java.awt.image.DataBufferInt: int[][] getBankData()` | batik |
| 40 | `org.w3c.dom.NodeList: org.w3c.dom.Node item(int)` | batik, jasml, xerces2.12 |
| 39 | `org.w3c.css.sac.LexicalUnit: org.w3c.css.sac.LexicalUnit getNextLexicalUnit()` | batik |
| 38 | `java.awt.image.RenderedImage: java.awt.image.SampleModel getSampleModel()` | batik |
| 38 | `java.util.Iterator: java.lang.Object next()` | axion, batik, freemind, jasml, javacc5, javacc8, proguard4, xerces2.10, xerces2.12 |
| 33 | `java.awt.image.Raster: int[] getPixels(int,int,int,int,int[])` | batik |
| 33 | `java.text.AttributedCharacterIterator: java.lang.Object getAttribute(java.text.AttributedCharacterIterator$Attribute)` | batik |
| 32 | `java.util.Vector: java.lang.Object elementAt(int)` | batik, xerces2.12 |
| 27 | `java.awt.image.Raster: java.awt.Rectangle getBounds()` | batik |
| 23 | `java.awt.image.RenderedImage: java.awt.image.WritableRaster copyData(java.awt.image.WritableRaster)` | batik |
| 21 | `java.awt.image.WritableRaster: java.awt.image.WritableRaster createWritableTranslatedChild(int,int)` | batik |
| 21 | `java.awt.image.renderable.RenderableImage: java.awt.image.RenderedImage createRendering(java.awt.image.renderable.RenderContext)` | batik |
| 20 | `java.lang.Class: java.lang.Object newInstance()` | axion, batik, freemind, xerces2.10, xerces2.12 |
| 20 | `org.w3c.dom.Document: org.w3c.dom.Element getDocumentElement()` | batik, xerces2.12 |
| 20 | `org.w3c.dom.Node: org.w3c.dom.Node appendChild(org.w3c.dom.Node)` | batik, xerces2.12 |
| 18 | `java.awt.image.RenderedImage: java.awt.image.Raster getData(java.awt.Rectangle)` | batik |
| 17 | `java.awt.Shape: java.awt.Rectangle getBounds()` | batik |
| 17 | `org.w3c.dom.Node: org.w3c.dom.Node getPreviousSibling()` | batik, xerces2.12 |
| 16 | `java.nio.file.Path: java.io.File toFile()` | axion, batik, jasml, javacc5, javacc8, proguard4 |
| 16 | `org.w3c.dom.Node: org.w3c.dom.NodeList getChildNodes()` | jasml, xerces2.12 |
| 15 | `java.util.Vector: java.lang.Object lastElement()` | batik |
| 15 | `org.w3c.dom.NamedNodeMap: org.w3c.dom.Node item(int)` | batik, jasml, xerces2.12 |
| 14 | `java.awt.image.WritableRaster: java.awt.image.WritableRaster createWritableChild(int,int,int,int,int,int,int[])` | batik |
| 13 | `java.util.List: java.util.Iterator iterator()` | batik, freemind |
| 11 | `org.w3c.dom.Node: org.w3c.dom.NamedNodeMap getAttributes()` | batik, jasml, xerces2.12 |
| 11 | `org.w3c.dom.events.DocumentEvent: org.w3c.dom.events.Event createEvent(java.lang.String)` | batik |
| 11 | `org.w3c.dom.svg.SVGDocument: org.w3c.dom.svg.SVGSVGElement getRootElement()` | batik |
| 10 | `org.w3c.dom.NamedNodeMap: org.w3c.dom.Node getNamedItem(java.lang.String)` | xerces2.12 |
| 9 | `java.net.URLConnection: java.io.InputStream getInputStream()` | batik, freemind, xerces2.12 |
| 9 | `java.util.stream.Stream: java.util.stream.Stream filter(java.util.function.Predicate)` | axion, batik, jasml, javacc5, javacc8, proguard4, xerces2.10, xerces2.12 |
| 8 | `java.awt.Graphics2D: java.awt.geom.AffineTransform getTransform()` | batik |
| 8 | `java.util.Enumeration: java.lang.Object nextElement()` | axion, batik, xerces2.12 |
| 8 | `java.util.stream.BaseStream: java.util.Iterator iterator()` | axion, batik, jasml, javacc5, javacc8, proguard4, xerces2.10, xerces2.12 |
| 8 | `org.w3c.dom.Document: org.w3c.dom.Element createElementNS(java.lang.String,java.lang.String)` | batik, xerces2.12 |
| 8 | `org.w3c.dom.DocumentType: org.w3c.dom.NamedNodeMap getEntities()` | xerces2.12 |
| 8 | `org.w3c.dom.Element: org.w3c.dom.Node getParentNode()` | xerces2.12 |
| 7 | `java.awt.Graphics2D: java.awt.Composite getComposite()` | batik |
| 7 | `java.awt.Graphics2D: java.lang.Object getRenderingHint(java.awt.RenderingHints$Key)` | batik |
| 7 | `java.awt.Graphics: java.awt.Shape getClip()` | batik |
| 7 | `java.awt.image.Raster: java.awt.image.Raster createTranslatedChild(int,int)` | batik |
| 7 | `java.awt.image.RenderedImage: java.lang.Object getProperty(java.lang.String)` | batik |
| 7 | `java.lang.ref.SoftReference: java.lang.Object get()` | batik |
| 7 | `java.nio.file.Path: java.nio.file.Path resolve(java.lang.String)` | axion, javacc5, javacc8, proguard4 |
| 7 | `java.nio.file.Path: java.nio.file.Path toAbsolutePath()` | batik, javacc5, javacc8 |
| 7 | `java.util.Map: java.lang.Object get(java.lang.Object)` | batik |
| 7 | `java.util.Set: java.util.Iterator iterator()` | axion, batik, xerces2.12 |
| 7 | `org.w3c.dom.Element: org.w3c.dom.Attr getAttributeNodeNS(java.lang.String,java.lang.String)` | batik, xerces2.12 |
| 7 | `org.w3c.dom.Node: org.w3c.dom.Node cloneNode(boolean)` | batik, xerces2.12 |
| 7 | `org.w3c.dom.events.Event: org.w3c.dom.events.EventTarget getCurrentTarget()` | batik |
| 6 | `java.awt.image.ColorModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 6 | `java.awt.image.ColorModel: java.awt.image.WritableRaster createCompatibleWritableRaster(int,int)` | batik |
| 6 | `java.lang.ClassLoader: java.io.InputStream getResourceAsStream(java.lang.String)` | axion, batik |
| 6 | `java.text.AttributedCharacterIterator: java.util.Map getAttributes()` | batik |
| 6 | `java.util.Map$Entry: java.lang.Object getKey()` | batik, xerces2.12 |
| 6 | `java.util.Map: java.lang.Object put(java.lang.Object,java.lang.Object)` | batik |
| 6 | `org.w3c.dom.Element: org.w3c.dom.Attr getAttributeNode(java.lang.String)` | xerces2.12 |
| 6 | `org.w3c.dom.NamedNodeMap: org.w3c.dom.Node setNamedItem(org.w3c.dom.Node)` | xerces2.12 |
| 6 | `org.w3c.dom.events.MutationEvent: org.w3c.dom.Node getRelatedNode()` | batik |
| 6 | `org.w3c.dom.svg.SVGLengthList: org.w3c.dom.svg.SVGLength getItem(int)` | batik |
| 5 | `java.awt.Graphics2D: java.awt.RenderingHints getRenderingHints()` | batik |
| 5 | `java.awt.image.DataBufferByte: byte[][] getBankData()` | batik |
| 5 | `java.awt.image.Raster: int[] getSamples(int,int,int,int,int,int[])` | batik |
| 5 | `java.awt.image.SampleModel: java.awt.image.SampleModel createCompatibleSampleModel(int,int)` | batik |
| 5 | `java.util.Map$Entry: java.lang.Object getValue()` | batik, xerces2.12 |
| 5 | `org.w3c.dom.Document: org.w3c.dom.Node importNode(org.w3c.dom.Node,boolean)` | batik |
| 5 | `org.w3c.dom.Document: org.w3c.dom.NodeList getElementsByTagNameNS(java.lang.String,java.lang.String)` | batik |
| 5 | `org.w3c.dom.Element: org.w3c.dom.NodeList getElementsByTagNameNS(java.lang.String,java.lang.String)` | batik |
| 5 | `org.w3c.dom.Node: org.w3c.dom.Node removeChild(org.w3c.dom.Node)` | batik, xerces2.12 |
| 4 | `java.util.Calendar: java.util.Date getTime()` | batik |
| 4 | `java.util.List: java.lang.Object get(int)` | batik, javacc8, xerces2.12 |
| 4 | `java.util.regex.Pattern: java.util.regex.Matcher matcher(java.lang.CharSequence)` | freemind, javacc8 |
| 4 | `org.w3c.dom.Attr: org.w3c.dom.Element getOwnerElement()` | batik, xerces2.12 |
| 4 | `org.w3c.dom.Document: org.w3c.dom.Element getElementById(java.lang.String)` | batik |
| 4 | `org.w3c.dom.Node: org.w3c.dom.Node getLastChild()` | xerces2.12 |
| 4 | `org.w3c.dom.svg.SVGURIReference: org.w3c.dom.svg.SVGAnimatedString getHref()` | batik |
| 3 | `java.awt.Graphics2D: java.awt.GraphicsConfiguration getDeviceConfiguration()` | batik |
| 3 | `java.awt.GraphicsConfiguration: java.awt.GraphicsDevice getDevice()` | batik |
| 3 | `java.awt.RenderingHints: java.lang.Object get(java.lang.Object)` | batik |
| 3 | `java.awt.Stroke: java.awt.Shape createStrokedShape(java.awt.Shape)` | batik |
| 3 | `java.awt.Toolkit: java.awt.Cursor createCustomCursor(java.awt.Image,java.awt.Point,java.lang.String)` | batik |
| 3 | `java.awt.Toolkit: java.awt.Image createImage(java.net.URL)` | batik |
| 3 | `java.awt.image.ComponentSampleModel: int[] getBandOffsets()` | batik |
| 3 | `java.awt.image.RenderedImage: java.awt.image.Raster getData()` | batik |
| 3 | `java.awt.image.renderable.RenderableImage: java.lang.Object getProperty(java.lang.String)` | batik |
| 3 | `java.lang.ClassLoader: java.net.URL getResource(java.lang.String)` | freemind |
| 3 | `java.net.URLConnection: java.net.URL getURL()` | batik, xerces2.12 |
| 3 | `java.security.MessageDigest: byte[] digest()` | javacc5, javacc8 |
| 3 | `javax.xml.stream.XMLStreamReader: char[] getTextCharacters()` | xerces2.12 |
| 3 | `javax.xml.stream.XMLStreamReader: javax.xml.stream.Location getLocation()` | xerces2.12 |
| 3 | `javax.xml.stream.events.XMLEvent: javax.xml.stream.events.Characters asCharacters()` | xerces2.12 |
| 3 | `org.w3c.css.sac.LexicalUnit: org.w3c.css.sac.LexicalUnit getParameters()` | batik |
| 3 | `org.w3c.css.sac.SelectorList: org.w3c.css.sac.Selector item(int)` | batik |
| 3 | `org.w3c.dom.Document: org.w3c.dom.Attr createAttributeNS(java.lang.String,java.lang.String)` | batik, xerces2.12 |
| 3 | `org.w3c.dom.Document: org.w3c.dom.Text createTextNode(java.lang.String)` | batik, xerces2.12 |
| 3 | `org.w3c.dom.Element: org.w3c.dom.Document getOwnerDocument()` | xerces2.12 |
| 3 | `org.w3c.dom.Node: org.w3c.dom.Node insertBefore(org.w3c.dom.Node,org.w3c.dom.Node)` | batik, xerces2.12 |
| 3 | `org.w3c.dom.events.MouseEvent: org.w3c.dom.events.EventTarget getRelatedTarget()` | batik |
| 2 | `java.awt.Graphics: java.awt.Graphics create()` | batik |
| 2 | `java.awt.GraphicsEnvironment: java.lang.String[] getAvailableFontFamilyNames()` | batik, freemind |
| 2 | `java.awt.RenderingHints: java.lang.Object put(java.lang.Object,java.lang.Object)` | batik |
| 2 | `java.awt.Shape: java.awt.geom.PathIterator getPathIterator(java.awt.geom.AffineTransform)` | batik |
| 2 | `java.awt.Toolkit: java.awt.Dimension getBestCursorSize(int,int)` | batik |
| 2 | `java.awt.Toolkit: java.awt.Dimension getScreenSize()` | freemind |
| 2 | `java.awt.image.DataBufferByte: byte[] getData()` | batik |
| 2 | `java.awt.image.Raster: int[] getPixel(int,int,int[])` | batik |
| 2 | `java.awt.image.Raster: java.awt.image.Raster createChild(int,int,int,int,int,int,int[])` | batik |
| 2 | `java.awt.image.Raster: java.lang.Object getDataElements(int,int,int,int,java.lang.Object)` | batik |
| 2 | `java.awt.image.renderable.RenderableImage: java.util.Vector getSources()` | batik |
| 2 | `java.lang.Class: java.lang.reflect.Method getMethod(java.lang.String,java.lang.Class[])` | batik, freemind |
| 2 | `java.lang.reflect.Method: java.lang.Object invoke(java.lang.Object,java.lang.Object[])` | batik, freemind |
| 2 | `java.util.ListIterator: java.lang.Object next()` | batik |
| 2 | `java.util.Vector: java.lang.Object clone()` | xerces2.12 |
| 2 | `java.util.Vector: java.lang.Object set(int,java.lang.Object)` | xerces2.12 |
| 2 | `javax.xml.parsers.DocumentBuilderFactory: javax.xml.parsers.DocumentBuilder newDocumentBuilder()` | jasml, xerces2.10 |
| 2 | `javax.xml.stream.XMLEventReader: javax.xml.stream.events.XMLEvent nextEvent()` | xerces2.12 |
| 2 | `javax.xml.stream.XMLEventReader: javax.xml.stream.events.XMLEvent peek()` | xerces2.12 |
| 2 | `javax.xml.stream.XMLStreamReader: javax.xml.namespace.NamespaceContext getNamespaceContext()` | xerces2.12 |
| 2 | `org.w3c.dom.Attr: org.w3c.dom.Document getOwnerDocument()` | xerces2.12 |
| 2 | `org.w3c.dom.Document: org.w3c.dom.Attr createAttribute(java.lang.String)` | batik, xerces2.12 |
| 2 | `org.w3c.dom.Document: org.w3c.dom.DOMImplementation getImplementation()` | xerces2.12 |
| 2 | `org.w3c.dom.DocumentType: org.w3c.dom.NamedNodeMap getNotations()` | xerces2.12 |
| 2 | `org.w3c.dom.Element: org.w3c.dom.Attr setAttributeNode(org.w3c.dom.Attr)` | batik, xerces2.12 |
| 2 | `org.w3c.dom.svg.SVGImageElement: org.w3c.dom.svg.SVGAnimatedLength getHeight()` | batik |
| 2 | `org.w3c.dom.svg.SVGImageElement: org.w3c.dom.svg.SVGAnimatedLength getWidth()` | batik |
| 2 | `org.w3c.dom.svg.SVGNumberList: org.w3c.dom.svg.SVGNumber getItem(int)` | batik |
| 2 | `org.w3c.dom.svg.SVGPointList: org.w3c.dom.svg.SVGPoint getItem(int)` | batik |
| 2 | `org.w3c.dom.svg.SVGTransformable: org.w3c.dom.svg.SVGAnimatedTransformList getTransform()` | batik |
| 1 | `java.awt.Component: java.awt.Container getParent()` | freemind |
| 1 | `java.awt.Font: java.awt.Font deriveFont(float)` | batik |
| 1 | `java.awt.GraphicsConfiguration: java.awt.image.ColorModel getColorModel()` | batik |
| 1 | `java.awt.Toolkit: java.awt.Insets getScreenInsets(java.awt.GraphicsConfiguration)` | freemind |
| 1 | `java.awt.color.ColorSpace: float[] fromCIEXYZ(float[])` | batik |
| 1 | `java.awt.color.ICC_Profile: byte[] getData(int)` | batik |
| 1 | `java.awt.font.GlyphVector: java.awt.Shape getGlyphOutline(int)` | batik |
| 1 | `java.awt.font.GlyphVector: java.awt.font.FontRenderContext getFontRenderContext()` | batik |
| 1 | `java.awt.font.GlyphVector: java.awt.font.GlyphMetrics getGlyphMetrics(int)` | batik |
| 1 | `java.awt.font.GlyphVector: java.awt.geom.Point2D getGlyphPosition(int)` | batik |
| 1 | `java.awt.font.LineMetrics: float[] getBaselineOffsets()` | batik |
| 1 | `java.awt.image.ColorModel: java.awt.image.ColorModel coerceData(java.awt.image.WritableRaster,boolean)` | batik |
| 1 | `java.awt.image.Raster: java.awt.image.WritableRaster createCompatibleWritableRaster()` | batik |
| 1 | `java.awt.image.SinglePixelPackedSampleModel: int[] getBitOffsets()` | batik |
| 1 | `java.lang.Class: java.lang.reflect.Field getDeclaredField(java.lang.String)` | freemind |
| 1 | `java.lang.ClassLoader: java.util.Enumeration getResources(java.lang.String)` | batik |
| 1 | `java.lang.Process: java.io.InputStream getErrorStream()` | freemind |
| 1 | `java.lang.Process: java.io.InputStream getInputStream()` | freemind |
| 1 | `java.lang.Process: java.io.OutputStream getOutputStream()` | freemind |
| 1 | `java.lang.Runtime: java.lang.Process exec(java.lang.String[])` | freemind |
| 1 | `java.lang.Thread: java.lang.ClassLoader getContextClassLoader()` | axion |
| 1 | `java.lang.ref.Reference: java.lang.Object get()` | batik |
| 1 | `java.net.URI: java.net.URL toURL()` | freemind |
| 1 | `java.security.CodeSource: java.net.URL getLocation()` | freemind |
| 1 | `java.security.ProtectionDomain: java.security.CodeSource getCodeSource()` | freemind |
| 1 | `java.util.Calendar: java.lang.Object clone()` | batik |
| 1 | `java.util.HashMap: java.lang.Object get(java.lang.Object)` | batik |
| 1 | `java.util.HashMap: java.util.Set entrySet()` | batik |
| 1 | `java.util.Hashtable: java.util.Set entrySet()` | xerces2.12 |
| 1 | `java.util.List: java.util.List subList(int,int)` | batik |
| 1 | `java.util.List: java.util.ListIterator listIterator(int)` | batik |
| 1 | `java.util.ListIterator: java.lang.Object previous()` | batik |
| 1 | `java.util.Map: java.util.Set entrySet()` | batik |
| 1 | `java.util.Vector: java.lang.Object get(int)` | javacc5 |
| 1 | `java.util.logging.Logger: java.util.logging.Handler[] getHandlers()` | freemind |
| 1 | `java.util.logging.Logger: java.util.logging.Logger getParent()` | freemind |
| 1 | `java.util.stream.Stream: java.util.stream.Stream sorted()` | batik |
| 1 | `javax.swing.DefaultComboBoxModel: java.lang.Object getSelectedItem()` | freemind |
| 1 | `javax.xml.stream.events.Attribute: javax.xml.namespace.QName getName()` | xerces2.12 |
| 1 | `javax.xml.stream.events.EndElement: java.util.Iterator getNamespaces()` | xerces2.12 |
| 1 | `javax.xml.stream.events.EndElement: javax.xml.namespace.QName getName()` | xerces2.12 |
| 1 | `javax.xml.stream.events.EndElement: javax.xml.stream.Location getLocation()` | xerces2.12 |
| 1 | `javax.xml.stream.events.StartElement: java.util.Iterator getAttributes()` | xerces2.12 |
| 1 | `javax.xml.stream.events.StartElement: java.util.Iterator getNamespaces()` | xerces2.12 |
| 1 | `javax.xml.stream.events.StartElement: javax.xml.namespace.NamespaceContext getNamespaceContext()` | xerces2.12 |
| 1 | `javax.xml.stream.events.StartElement: javax.xml.namespace.QName getName()` | xerces2.12 |
| 1 | `javax.xml.stream.events.StartElement: javax.xml.stream.Location getLocation()` | xerces2.12 |
| 1 | `javax.xml.stream.events.XMLEvent: javax.xml.stream.Location getLocation()` | xerces2.12 |
| 1 | `javax.xml.stream.events.XMLEvent: javax.xml.stream.events.EndElement asEndElement()` | xerces2.12 |
| 1 | `javax.xml.stream.events.XMLEvent: javax.xml.stream.events.StartElement asStartElement()` | xerces2.12 |
| 1 | `org.w3c.css.sac.Parser: org.w3c.css.sac.LexicalUnit parsePropertyValue(org.w3c.css.sac.InputSource)` | batik |
| 1 | `org.w3c.dom.DOMImplementation: org.w3c.dom.Document createDocument(java.lang.String,java.lang.String,org.w3c.dom.DocumentType)` | batik |
| 1 | `org.w3c.dom.Document: org.w3c.dom.CDATASection createCDATASection(java.lang.String)` | xerces2.12 |
| 1 | `org.w3c.dom.Document: org.w3c.dom.Comment createComment(java.lang.String)` | xerces2.12 |
| 1 | `org.w3c.dom.Document: org.w3c.dom.Element createElement(java.lang.String)` | xerces2.12 |
| 1 | `org.w3c.dom.Document: org.w3c.dom.EntityReference createEntityReference(java.lang.String)` | xerces2.12 |
| 1 | `org.w3c.dom.Document: org.w3c.dom.NodeList getChildNodes()` | jasml |
| 1 | `org.w3c.dom.Document: org.w3c.dom.ProcessingInstruction createProcessingInstruction(java.lang.String,java.lang.String)` | xerces2.12 |
| 1 | `org.w3c.dom.Element: org.w3c.dom.Attr setAttributeNodeNS(org.w3c.dom.Attr)` | xerces2.12 |
| 1 | `org.w3c.dom.Element: org.w3c.dom.NamedNodeMap getAttributes()` | xerces2.12 |
| 1 | `org.w3c.dom.NamedNodeMap: org.w3c.dom.Node setNamedItemNS(org.w3c.dom.Node)` | xerces2.12 |
| 1 | `org.w3c.dom.svg.SVGAnimatedPreserveAspectRatio: org.w3c.dom.svg.SVGPreserveAspectRatio getAnimVal()` | batik |
| 1 | `org.w3c.dom.svg.SVGAnimatedRect: org.w3c.dom.svg.SVGRect getAnimVal()` | batik |
| 1 | `org.w3c.dom.svg.SVGAnimatedTransformList: org.w3c.dom.svg.SVGTransformList getAnimVal()` | batik |
| 1 | `org.w3c.dom.svg.SVGImageElement: org.w3c.dom.svg.SVGAnimatedLength getX()` | batik |
| 1 | `org.w3c.dom.svg.SVGImageElement: org.w3c.dom.svg.SVGAnimatedLength getY()` | batik |
| 1 | `org.w3c.dom.svg.SVGImageElement: org.w3c.dom.svg.SVGAnimatedPreserveAspectRatio getPreserveAspectRatio()` | batik |
| 1 | `org.w3c.dom.svg.SVGPathSegList: org.w3c.dom.svg.SVGPathSeg getItem(int)` | batik |
| 1 | `org.w3c.dom.svg.SVGTextContentElement: org.w3c.dom.svg.SVGAnimatedEnumeration getLengthAdjust()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextContentElement: org.w3c.dom.svg.SVGAnimatedLength getTextLength()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextPositioningElement: org.w3c.dom.svg.SVGAnimatedLengthList getDx()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextPositioningElement: org.w3c.dom.svg.SVGAnimatedLengthList getDy()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextPositioningElement: org.w3c.dom.svg.SVGAnimatedLengthList getX()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextPositioningElement: org.w3c.dom.svg.SVGAnimatedLengthList getY()` | batik |
| 1 | `org.w3c.dom.svg.SVGTextPositioningElement: org.w3c.dom.svg.SVGAnimatedNumberList getRotate()` | batik |
| 1 | `org.w3c.dom.svg.SVGTransform: org.w3c.dom.svg.SVGMatrix getMatrix()` | batik |
| 1 | `org.w3c.dom.svg.SVGUseElement: org.w3c.dom.svg.SVGAnimatedLength getX()` | batik |
| 1 | `org.w3c.dom.svg.SVGUseElement: org.w3c.dom.svg.SVGAnimatedLength getY()` | batik |
| 1 | `org.xml.sax.EntityResolver: org.xml.sax.InputSource resolveEntity(java.lang.String,java.lang.String)` | xerces2.12 |
| 1 | `org.xml.sax.XMLReader: java.lang.Object getProperty(java.lang.String)` | batik |
| 1 | `org.xml.sax.ext.EntityResolver2: org.xml.sax.InputSource getExternalSubset(java.lang.String,java.lang.String)` | xerces2.12 |
| 1 | `org.xml.sax.ext.EntityResolver2: org.xml.sax.InputSource resolveEntity(java.lang.String,java.lang.String,java.lang.String,java.lang.String)` | xerces2.12 |
