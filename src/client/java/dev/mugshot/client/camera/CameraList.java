package dev.mugshot.client.camera;

import dev.mugshot.Mugshot;
import java.lang.foreign.AddressLayout;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Names of the connected cameras. OpenCV only knows cameras by number, so on Windows the names are read from
 * DirectShow, in the same order OpenCV's DirectShow backend numbers them.
 */
public final class CameraList {
	private static final ValueLayout.OfInt INT = ValueLayout.JAVA_INT;
	private static final AddressLayout PTR = ValueLayout.ADDRESS;

	private CameraList() {
	}

	/** Looks up the names in the background. The list index is the camera index; empty if names aren't available. */
	public static CompletableFuture<List<String>> load() {
		CompletableFuture<List<String>> result = new CompletableFuture<>();
		Thread t = new Thread(() -> {
			List<String> names = List.of();
			if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
				try {
					names = directShowNames();
				} catch (Throwable e) {
					Mugshot.LOGGER.warn("[Mugshot] could not read camera names", e);
				}
			}
			result.complete(names);
		}, "Mugshot camera list");
		t.setDaemon(true);
		t.start();
		return result;
	}

	private static List<String> directShowNames() throws Throwable {
		List<String> names = new ArrayList<>();
		try (Arena arena = Arena.ofConfined()) {
			SymbolLookup ole32 = SymbolLookup.libraryLookup("ole32", arena);
			SymbolLookup oleaut32 = SymbolLookup.libraryLookup("oleaut32", arena);
			Linker linker = Linker.nativeLinker();
			var coInitialize = linker.downcallHandle(ole32.find("CoInitializeEx").orElseThrow(), FunctionDescriptor.of(INT, PTR, INT));
			var coUninitialize = linker.downcallHandle(ole32.find("CoUninitialize").orElseThrow(), FunctionDescriptor.ofVoid());
			var coCreateInstance = linker.downcallHandle(ole32.find("CoCreateInstance").orElseThrow(), FunctionDescriptor.of(INT, PTR, PTR, INT, PTR, PTR));
			SymbolLookup advapi32 = SymbolLookup.libraryLookup("advapi32", arena);
			var regGetValue = linker.downcallHandle(advapi32.find("RegGetValueW").orElseThrow(),
				FunctionDescriptor.of(INT, PTR, PTR, PTR, INT, PTR, PTR, PTR));
			var variantClear = linker.downcallHandle(oleaut32.find("VariantClear").orElseThrow(), FunctionDescriptor.of(INT, PTR));

			check((int) coInitialize.invokeExact(MemorySegment.NULL, 0), "CoInitializeEx");
			MemorySegment devEnum = MemorySegment.NULL;
			MemorySegment monikers = MemorySegment.NULL;
			try {
				MemorySegment out = arena.allocate(PTR);
				check((int) coCreateInstance.invokeExact(guid(arena, "62BE5D10-60EB-11D0-BD3B-00A0C911CE86"), MemorySegment.NULL, 1,
					guid(arena, "29840822-5B84-11D0-BD3B-00A0C911CE86"), out), "CoCreateInstance");
				devEnum = out.get(PTR, 0);

				// ICreateDevEnum::CreateClassEnumerator(video input devices); S_FALSE and null when there are none.
				out.set(PTR, 0, MemorySegment.NULL);
				check((int) method(linker, devEnum, 3, PTR, PTR, INT)
					.invoke(devEnum, guid(arena, "860BB310-5D01-11D0-BD3B-00A0C911CE86"), out, 0), "CreateClassEnumerator");
				monikers = out.get(PTR, 0);
				if (monikers.address() == 0) {
					return names;
				}

				MemorySegment propertyBagId = guid(arena, "55272A00-42CB-11CE-8135-00AA004BB851");
				MemorySegment friendlyName = arena.allocateFrom("FriendlyName", StandardCharsets.UTF_16LE);
				MemorySegment devicePath = arena.allocateFrom("DevicePath", StandardCharsets.UTF_16LE);
				MemorySegment variant = arena.allocate(24, 8);
				MemorySegment value = arena.allocate(512, 8);
				MemorySegment valueSize = arena.allocate(INT);
				// IEnumMoniker::Next
				while ((int) method(linker, monikers, 3, INT, PTR, PTR).invoke(monikers, 1, out, MemorySegment.NULL) == 0) {
					MemorySegment moniker = out.get(PTR, 0);
					// IMoniker::BindToStorage. OpenCV skips devices where this fails, so they don't get a number.
					int bound = (int) method(linker, moniker, 9, PTR, PTR, PTR, PTR)
						.invoke(moniker, MemorySegment.NULL, MemorySegment.NULL, propertyBagId, out);
					if (bound >= 0) {
						MemorySegment bag = out.get(PTR, 0);
						String name = "";
						for (MemorySegment property : List.of(friendlyName, devicePath)) {
							variant.fill((byte) 0);
							// IPropertyBag::Read; VT_BSTR = 8
							int read = (int) method(linker, bag, 3, PTR, PTR, PTR).invoke(bag, property, variant, MemorySegment.NULL);
							if (read < 0 || variant.get(ValueLayout.JAVA_SHORT, 0) != 8) {
								continue;
							}
							String text = variant.get(PTR, 8).reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_16LE);
							int cleared = (int) variantClear.invokeExact(variant);
							if (property == friendlyName) {
								name = text;
								continue;
							}
							// DirectShow often just says "USB Video Device"; Windows keeps the real product name in the registry.
							// The path is usb#(vendor and product)#(instance)#..., which is also the registry key below Enum.
							String[] parts = text.split("#");
							if (parts.length < 4 || !text.startsWith("\\\\?\\")) {
								continue;
							}
							String key = "SYSTEM\\CurrentControlSet\\Enum\\" + parts[0].substring(4) + "\\" + parts[1] + "\\" + parts[2];
							for (String entry : List.of("DeviceDesc", "FriendlyName")) {
								valueSize.set(INT, 0, (int) value.byteSize());
								// HKEY_LOCAL_MACHINE, RRF_RT_REG_SZ = 2
								int error = (int) regGetValue.invokeExact(MemorySegment.ofAddress(0xFFFFFFFF80000002L),
									arena.allocateFrom(key, StandardCharsets.UTF_16LE), arena.allocateFrom(entry, StandardCharsets.UTF_16LE),
									2, MemorySegment.NULL, value, valueSize);
								if (error == 0) {
									// DeviceDesc can look like "@oem39.inf,%some.key%;Razer Kiyo Pro".
									String found = value.getString(0, StandardCharsets.UTF_16LE);
									name = found.startsWith("@") ? found.substring(found.lastIndexOf(';') + 1) : found;
								}
							}
						}
						names.add(name.isBlank() ? "Camera " + (names.size() + 1) : name);
						release(linker, bag);
					}
					release(linker, moniker);
				}
			} finally {
				release(linker, monikers);
				release(linker, devEnum);
				coUninitialize.invokeExact();
			}
		}
		return names;
	}

	/** Method number {@code index} of a COM object; the object itself is always the first argument. */
	private static java.lang.invoke.MethodHandle method(Linker linker, MemorySegment object, int index, MemoryLayout... args) {
		MemorySegment vtable = object.reinterpret(PTR.byteSize()).get(PTR, 0).reinterpret(PTR.byteSize() * (index + 1));
		MemoryLayout[] all = new MemoryLayout[args.length + 1];
		all[0] = PTR;
		System.arraycopy(args, 0, all, 1, args.length);
		return linker.downcallHandle(vtable.getAtIndex(PTR, index), FunctionDescriptor.of(INT, all));
	}

	private static void release(Linker linker, MemorySegment object) throws Throwable {
		if (object.address() != 0) {
			int refs = (int) method(linker, object, 2).invoke(object);
		}
	}

	private static MemorySegment guid(Arena arena, String text) {
		UUID id = UUID.fromString(text);
		long hi = id.getMostSignificantBits();
		MemorySegment s = arena.allocate(16, 8);
		s.set(INT, 0, (int) (hi >>> 32));
		s.set(ValueLayout.JAVA_SHORT, 4, (short) (hi >>> 16));
		s.set(ValueLayout.JAVA_SHORT, 6, (short) hi);
		s.set(ValueLayout.JAVA_LONG, 8, Long.reverseBytes(id.getLeastSignificantBits()));
		return s;
	}

	private static void check(int hresult, String what) {
		if (hresult < 0) {
			throw new IllegalStateException(what + " failed: 0x" + Integer.toHexString(hresult));
		}
	}
}
