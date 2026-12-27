package name.abuchen.portfolio.ui.views;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.Pointer;
import com.sun.jna.ptr.PointerByReference;

/** Local generic passwords. The native bindings are only loaded on macOS. */
@SuppressWarnings("nls")
final class IBFlexKeychain
{
    private static final String SERVICE = "Portfolio Performance RM Edition - IBKR Flex";

    private IBFlexKeychain()
    {
    }

    static boolean supported()
    {
        if (!"Mac OS X".equals(System.getProperty("os.name")))
            return false;
        try
        {
            return Mac.SECURITY != null && Mac.CF != null;
        }
        catch (LinkageError | RuntimeException e)
        {
            return false;
        }
    }

    static String account(String portfolio, String query)
    {
        if (portfolio == null || query == null || !query.matches("[0-9]{1,30}")
                        || !UUID.fromString(portfolio).toString().equals(portfolio))
            throw new IllegalArgumentException();
        return portfolio + "/" + query;
    }

    // Only check existence here. Reading the password requires an explicit download.
    static boolean contains(String portfolio, String query)
    {
        if (!supported())
            return false;
        try (var match = Mac.match(account(portfolio, query)))
        {
            return Mac.SECURITY.SecItemCopyMatching(match.ref, null) == 0;
        }
        catch (LinkageError | RuntimeException e)
        {
            return false;
        }
    }

    static String load(String portfolio, String query) throws IOException
    {
        if (!supported())
            throw new IOException();
        try (var match = Mac.match(account(portfolio, query)))
        {
            match.put("kSecReturnData", Mac.constant(Mac.CORE, "kCFBooleanTrue"));
            var result = new PointerByReference();
            if (Mac.SECURITY.SecItemCopyMatching(match.ref, result) != 0 || result.getValue() == null)
                throw new IOException();
            var data = result.getValue();
            try
            {
                if (Mac.CF.CFGetTypeID(data) != Mac.CF.CFDataGetTypeID())
                    throw new IOException();
                long length = Mac.CF.CFDataGetLength(data);
                if (length < 1 || length > 256)
                    throw new IOException();
                byte[] bytes = Mac.CF.CFDataGetBytePtr(data).getByteArray(0, (int) length);
                try
                {
                    String token = new String(bytes, StandardCharsets.US_ASCII);
                    if (!token.matches("[a-zA-Z0-9._~-]{1,256}"))
                        throw new IOException();
                    return token;
                }
                finally
                {
                    Arrays.fill(bytes, (byte) 0);
                }
            }
            finally
            {
                Mac.CF.CFRelease(data);
            }
        }
        catch (LinkageError | RuntimeException e)
        {
            throw new IOException();
        }
    }

    static void save(String portfolio, String query, String token) throws IOException
    {
        if (!supported() || token == null || !token.matches("[a-zA-Z0-9._~-]{1,256}"))
            throw new IOException();

        byte[] bytes = token.getBytes(StandardCharsets.US_ASCII);
        try (var attributes = Mac.match(account(portfolio, query)))
        {
            attributes.password(bytes);
            int status = Mac.SECURITY.SecItemAdd(attributes.ref, null);
            if (status == Mac.DUPLICATE)
            {
                try (var match = Mac.match(account(portfolio, query)); var update = new Mac())
                {
                    update.password(bytes);
                    status = Mac.SECURITY.SecItemUpdate(match.ref, update.ref);
                }
            }
            if (status != 0)
                throw new IOException();
        }
        catch (LinkageError | RuntimeException e)
        {
            throw new IOException();
        }
        finally
        {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    private static final class Mac implements AutoCloseable
    {
        private interface Security extends Library
        {
            int SecItemCopyMatching(Pointer query, PointerByReference result);

            int SecItemAdd(Pointer attributes, PointerByReference result);

            int SecItemUpdate(Pointer query, Pointer changes);
        }

        private interface Core extends Library
        {
            Pointer CFDictionaryCreateMutable(Pointer allocator, long capacity, Pointer keys, Pointer values);

            void CFDictionarySetValue(Pointer dictionary, Pointer key, Pointer value);

            Pointer CFStringCreateWithCString(Pointer allocator, String value, int encoding);

            Pointer CFDataCreate(Pointer allocator, byte[] bytes, long length);

            long CFDataGetLength(Pointer data);

            Pointer CFDataGetBytePtr(Pointer data);

            long CFGetTypeID(Pointer data);

            long CFDataGetTypeID();

            void CFRelease(Pointer ref);
        }

        private static final int DUPLICATE = -25299;
        private static final int UTF8 = 0x08000100;
        private static final String CORE_PATH = "/System/Library/Frameworks/CoreFoundation.framework/CoreFoundation";
        private static final String SEC_PATH = "/System/Library/Frameworks/Security.framework/Security";
        private static final NativeLibrary CORE = NativeLibrary.getInstance(CORE_PATH);
        private static final NativeLibrary SEC = NativeLibrary.getInstance(SEC_PATH);
        private static final Core CF = Native.load(CORE_PATH, Core.class);
        private static final Security SECURITY = Native.load(SEC_PATH, Security.class);
        private final Pointer ref;

        private Mac()
        {
            // Callback structs are exported by value. CFString constants are exported as pointers.
            ref = java.util.Objects.requireNonNull(CF.CFDictionaryCreateMutable(null, 0,
                            CORE.getGlobalVariableAddress("kCFTypeDictionaryKeyCallBacks"),
                            CORE.getGlobalVariableAddress("kCFTypeDictionaryValueCallBacks")));
        }

        private static Pointer constant(NativeLibrary library, String name)
        {
            return java.util.Objects.requireNonNull(library.getGlobalVariableAddress(name).getPointer(0));
        }

        private static Mac match(String account)
        {
            var match = new Mac();
            try
            {
                match.put("kSecClass", constant(SEC, "kSecClassGenericPassword"));
                match.owned("kSecAttrService", CF.CFStringCreateWithCString(null, SERVICE, UTF8));
                match.owned("kSecAttrAccount", CF.CFStringCreateWithCString(null, account, UTF8));
                return match;
            }
            catch (RuntimeException | LinkageError e)
            {
                match.close();
                throw e;
            }
        }

        private void put(String key, Pointer value)
        {
            CF.CFDictionarySetValue(ref, constant(SEC, key), value);
        }

        private void owned(String key, Pointer value)
        {
            java.util.Objects.requireNonNull(value);
            try
            {
                put(key, value);
            }
            finally
            {
                CF.CFRelease(value);
            }
        }

        private void password(byte[] bytes)
        {
            owned("kSecValueData", CF.CFDataCreate(null, bytes, bytes.length));
        }

        @Override
        public void close()
        {
            CF.CFRelease(ref);
        }
    }
}
