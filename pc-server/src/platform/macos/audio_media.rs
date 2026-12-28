//! Zero-dependency macOS CoreAudio master volume (VirtualMainVolume + scalar fallback),
//! mute, and persistent-UID audio output device switcher.

use crate::protocol::{AUDIO_MUTE_KEEP, AUDIO_MUTE_SET, AUDIO_MUTE_TOGGLE, AUDIO_MUTE_UNSET};
use std::ffi::{c_char, c_void, CStr};
use std::mem::size_of;
use std::ptr;

type AudioObjectID = u32;
type OSStatus = i32;
type CFStringRef = *const c_void;

#[repr(C)]
#[derive(Clone, Copy)]
struct AudioObjectPropertyAddress {
    m_selector: u32,
    m_scope: u32,
    m_element: u32,
}

const fn fourcc(bytes: &[u8; 4]) -> u32 {
    ((bytes[0] as u32) << 24)
        | ((bytes[1] as u32) << 16)
        | ((bytes[2] as u32) << 8)
        | (bytes[3] as u32)
}

const K_AUDIO_OBJECT_SYSTEM_OBJECT: AudioObjectID = 1;
const K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL: u32 = fourcc(b"glob");
const K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT: u32 = fourcc(b"outp");
const K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN: u32 = 0;

const K_AUDIO_HARDWARE_PROPERTY_DEVICES: u32 = fourcc(b"dev#");
const K_AUDIO_HARDWARE_PROPERTY_DEFAULT_OUTPUT_DEVICE: u32 = fourcc(b"dOut");
const K_AUDIO_OBJECT_PROPERTY_NAME: u32 = fourcc(b"lnam");
const K_AUDIO_DEVICE_PROPERTY_DEVICE_UID: u32 = fourcc(b"uid ");
const K_AUDIO_DEVICE_PROPERTY_STREAM_CONFIGURATION: u32 = fourcc(b"slay");
const K_AUDIO_DEVICE_PROPERTY_TRANSPORT_TYPE: u32 = fourcc(b"tran");
const K_AUDIO_HARDWARE_SERVICE_VIRTUAL_MAIN_VOLUME: u32 = fourcc(b"vmvc");
const K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR: u32 = fourcc(b"volm");
const K_AUDIO_DEVICE_PROPERTY_MUTE: u32 = fourcc(b"mute");

const K_AUDIO_DEVICE_TRANSPORT_BLUETOOTH: u32 = fourcc(b"blue");
const K_AUDIO_DEVICE_TRANSPORT_BLUETOOTH_LE: u32 = fourcc(b"blea");
const K_AUDIO_DEVICE_TRANSPORT_HDMI: u32 = fourcc(b"hdmi");
const K_AUDIO_DEVICE_TRANSPORT_DISPLAYPORT: u32 = fourcc(b"dprt");
const K_AUDIO_DEVICE_TRANSPORT_AIRPLAY: u32 = fourcc(b"airp");
const K_AUDIO_DEVICE_TRANSPORT_BUILT_IN: u32 = fourcc(b"bltn");

const K_CF_STRING_ENCODING_UTF8: u32 = 0x0800_0100;

#[link(name = "CoreAudio", kind = "framework")]
extern "C" {
    fn AudioObjectHasProperty(
        in_object_id: AudioObjectID,
        in_address: *const AudioObjectPropertyAddress,
    ) -> u8;
    fn AudioObjectIsPropertySettable(
        in_object_id: AudioObjectID,
        in_address: *const AudioObjectPropertyAddress,
        out_is_settable: *mut u8,
    ) -> OSStatus;
    fn AudioObjectGetPropertyDataSize(
        in_object_id: AudioObjectID,
        in_address: *const AudioObjectPropertyAddress,
        in_qualifier_data_size: u32,
        in_qualifier_data: *const c_void,
        out_data_size: *mut u32,
    ) -> OSStatus;
    fn AudioObjectGetPropertyData(
        in_object_id: AudioObjectID,
        in_address: *const AudioObjectPropertyAddress,
        in_qualifier_data_size: u32,
        in_qualifier_data: *const c_void,
        io_data_size: *mut u32,
        out_data: *mut c_void,
    ) -> OSStatus;
    fn AudioObjectSetPropertyData(
        in_object_id: AudioObjectID,
        in_address: *const AudioObjectPropertyAddress,
        in_qualifier_data_size: u32,
        in_qualifier_data: *const c_void,
        in_data_size: u32,
        in_data: *const c_void,
    ) -> OSStatus;
}

#[link(name = "CoreFoundation", kind = "framework")]
extern "C" {
    fn CFStringGetLength(the_string: CFStringRef) -> isize;
    fn CFStringGetMaximumSizeForEncoding(length: isize, encoding: u32) -> isize;
    fn CFStringGetCString(
        the_string: CFStringRef,
        buffer: *mut c_char,
        buffer_size: isize,
        encoding: u32,
    ) -> u8;
    fn CFRelease(cf: *const c_void);
}

fn escape_json(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\t' => out.push_str("\\t"),
            c if (c as u32) < 0x20 => {}
            c => out.push(c),
        }
    }
    out
}

unsafe fn cfstring_to_rust(cf: CFStringRef) -> Option<String> {
    if cf.is_null() {
        return None;
    }
    let len = CFStringGetLength(cf);
    let max_size = CFStringGetMaximumSizeForEncoding(len, K_CF_STRING_ENCODING_UTF8) + 1;
    if max_size <= 1 || max_size > 16_384 {
        return None;
    }
    let mut buf = vec![0u8; max_size as usize];
    let ok = CFStringGetCString(
        cf,
        buf.as_mut_ptr() as *mut c_char,
        max_size,
        K_CF_STRING_ENCODING_UTF8,
    );
    if ok == 0 {
        return None;
    }
    CStr::from_ptr(buf.as_ptr() as *const c_char)
        .to_str()
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
}

fn read_cfstring_property(dev_id: AudioObjectID, selector: u32) -> Option<String> {
    let addr = AudioObjectPropertyAddress {
        m_selector: selector,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    let mut cf_str: CFStringRef = ptr::null();
    let mut size = size_of::<CFStringRef>() as u32;
    let st = unsafe {
        AudioObjectGetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            &mut size,
            &mut cf_str as *mut CFStringRef as *mut c_void,
        )
    };
    if st != 0 || cf_str.is_null() {
        return None;
    }
    let out = unsafe { cfstring_to_rust(cf_str) };
    unsafe { CFRelease(cf_str) };
    out
}

fn default_output_device() -> Option<AudioObjectID> {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_HARDWARE_PROPERTY_DEFAULT_OUTPUT_DEVICE,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    let mut dev_id: AudioObjectID = 0;
    let mut size = size_of::<AudioObjectID>() as u32;
    let st = unsafe {
        AudioObjectGetPropertyData(
            K_AUDIO_OBJECT_SYSTEM_OBJECT,
            &addr,
            0,
            ptr::null(),
            &mut size,
            &mut dev_id as *mut AudioObjectID as *mut c_void,
        )
    };
    if st == 0 && dev_id != 0 {
        Some(dev_id)
    } else {
        None
    }
}

/// Checks whether `dev_id` exposes at least one output audio channel using an 8-byte aligned
/// `AudioBufferList` buffer (`mNumberBuffers` at offset 0, `AudioBuffer[i].mNumberChannels` at `8 + i * 16`).
fn device_has_output_streams(dev_id: AudioObjectID) -> bool {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_DEVICE_PROPERTY_STREAM_CONFIGURATION,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    let mut size: u32 = 0;
    let st = unsafe {
        AudioObjectGetPropertyDataSize(dev_id, &addr, 0, ptr::null(), &mut size)
    };
    if st != 0 || (size as usize) < 8 || (size as usize) > 1_048_576 {
        return false;
    }
    // Allocate 8-byte aligned storage for AudioBufferList on 64-bit macOS (arm64 & x86_64)
    let words = (size as usize + 7) / 8;
    let mut aligned = vec![0u64; words];
    let st = unsafe {
        AudioObjectGetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            &mut size,
            aligned.as_mut_ptr() as *mut c_void,
        )
    };
    if st != 0 || (size as usize) < 4 {
        return false;
    }
    let byte_len = (size as usize).min(aligned.len() * 8);
    let bytes = unsafe { std::slice::from_raw_parts(aligned.as_ptr() as *const u8, byte_len) };
    let num_buffers = u32::from_ne_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]) as usize;
    let mut total_channels: u64 = 0;
    for i in 0..num_buffers {
        // On 64-bit macOS: offset 0 = mNumberBuffers (4B) + 4B pad; each AudioBuffer is 16B
        // { mNumberChannels: u32 (0..4), mDataByteSize: u32 (4..8), mData: *mut c_void (8..16) }
        let off = 8 + i.saturating_mul(16);
        if off + 4 > bytes.len() {
            break;
        }
        let ch = u32::from_ne_bytes([bytes[off], bytes[off + 1], bytes[off + 2], bytes[off + 3]]);
        total_channels = total_channels.saturating_add(ch as u64);
    }
    total_channels > 0
}

fn device_name(dev_id: AudioObjectID) -> Option<String> {
    read_cfstring_property(dev_id, K_AUDIO_OBJECT_PROPERTY_NAME)
}

fn device_uid(dev_id: AudioObjectID) -> String {
    read_cfstring_property(dev_id, K_AUDIO_DEVICE_PROPERTY_DEVICE_UID)
        .unwrap_or_else(|| dev_id.to_string())
}

fn device_transport_type(dev_id: AudioObjectID) -> u32 {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_DEVICE_PROPERTY_TRANSPORT_TYPE,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    let mut transport: u32 = 0;
    let mut size = size_of::<u32>() as u32;
    let st = unsafe {
        AudioObjectGetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            &mut size,
            &mut transport as *mut u32 as *mut c_void,
        )
    };
    if st == 0 {
        transport
    } else {
        0
    }
}

fn classify_output(name: &str, transport: u32) -> &'static str {
    let low = name.to_ascii_lowercase();
    if transport == K_AUDIO_DEVICE_TRANSPORT_BLUETOOTH
        || transport == K_AUDIO_DEVICE_TRANSPORT_BLUETOOTH_LE
        || low.contains("airpods")
        || low.contains("bluetooth")
    {
        "bt"
    } else if low.contains("headphone") || low.contains("headset") || low.contains("earbuds") {
        "headphones"
    } else if transport == K_AUDIO_DEVICE_TRANSPORT_HDMI
        || transport == K_AUDIO_DEVICE_TRANSPORT_DISPLAYPORT
        || transport == K_AUDIO_DEVICE_TRANSPORT_AIRPLAY
        || low.contains("hdmi")
        || low.contains("displayport")
        || low.contains("tv")
        || low.contains("airplay")
    {
        "hdmi"
    } else if transport == K_AUDIO_DEVICE_TRANSPORT_BUILT_IN
        || low.contains("speaker")
        || low.contains("macbook")
        || low.contains("imac")
        || low.contains("mac mini")
        || low.contains("mac studio")
    {
        "speakers"
    } else {
        "other"
    }
}

fn list_output_devices() -> Vec<(AudioObjectID, String, String, &'static str)> {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_HARDWARE_PROPERTY_DEVICES,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    let mut size: u32 = 0;
    let st = unsafe {
        AudioObjectGetPropertyDataSize(
            K_AUDIO_OBJECT_SYSTEM_OBJECT,
            &addr,
            0,
            ptr::null(),
            &mut size,
        )
    };
    if st != 0 || size == 0 {
        return Vec::new();
    }
    let count = (size as usize) / size_of::<AudioObjectID>();
    let mut ids = vec![0 as AudioObjectID; count];
    let st = unsafe {
        AudioObjectGetPropertyData(
            K_AUDIO_OBJECT_SYSTEM_OBJECT,
            &addr,
            0,
            ptr::null(),
            &mut size,
            ids.as_mut_ptr() as *mut c_void,
        )
    };
    if st != 0 {
        return Vec::new();
    }
    let mut out = Vec::new();
    for id in ids {
        if id == 0 || !device_has_output_streams(id) {
            continue;
        }
        let uid = device_uid(id);
        let name = device_name(id).unwrap_or_else(|| format!("Output {}", id));
        let kind = classify_output(&name, device_transport_type(id));
        out.push((id, uid, name, kind));
    }
    out
}

fn read_volume_prop(dev_id: AudioObjectID, selector: u32, element: u32) -> Option<f32> {
    let addr = AudioObjectPropertyAddress {
        m_selector: selector,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT,
        m_element: element,
    };
    if unsafe { AudioObjectHasProperty(dev_id, &addr) } == 0 {
        return None;
    }
    let mut vol: f32 = 0.0;
    let mut size = size_of::<f32>() as u32;
    let st = unsafe {
        AudioObjectGetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            &mut size,
            &mut vol as *mut f32 as *mut c_void,
        )
    };
    if st == 0 && vol.is_finite() {
        Some(vol.clamp(0.0, 1.0))
    } else {
        None
    }
}

fn write_volume_prop(dev_id: AudioObjectID, selector: u32, element: u32, scalar: f32) -> bool {
    let addr = AudioObjectPropertyAddress {
        m_selector: selector,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT,
        m_element: element,
    };
    if unsafe { AudioObjectHasProperty(dev_id, &addr) } == 0 {
        return false;
    }
    let mut settable: u8 = 0;
    if unsafe { AudioObjectIsPropertySettable(dev_id, &addr, &mut settable) } != 0 || settable == 0
    {
        return false;
    }
    let vol = scalar.clamp(0.0, 1.0);
    unsafe {
        AudioObjectSetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            size_of::<f32>() as u32,
            &vol as *const f32 as *const c_void,
        ) == 0
    }
}

fn read_device_volume_pct_opt(dev_id: AudioObjectID) -> Option<u8> {
    let scalar = read_volume_prop(dev_id, K_AUDIO_HARDWARE_SERVICE_VIRTUAL_MAIN_VOLUME, 0)
        .or_else(|| read_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 0))
        .or_else(|| {
            match (
                read_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 1),
                read_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 2),
            ) {
                (Some(l), Some(r)) => Some((l + r) * 0.5),
                (Some(l), None) => Some(l),
                (None, Some(r)) => Some(r),
                (None, None) => None,
            }
        })?;
    Some((scalar * 100.0).round().clamp(0.0, 100.0) as u8)
}

fn read_mute_element(dev_id: AudioObjectID, element: u32) -> Option<bool> {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_DEVICE_PROPERTY_MUTE,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT,
        m_element: element,
    };
    if unsafe { AudioObjectHasProperty(dev_id, &addr) } == 0 {
        return None;
    }
    let mut val: u32 = 0;
    let mut size = size_of::<u32>() as u32;
    let st = unsafe {
        AudioObjectGetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            &mut size,
            &mut val as *mut u32 as *mut c_void,
        )
    };
    if st == 0 {
        Some(val != 0)
    } else {
        None
    }
}

fn write_mute_element(dev_id: AudioObjectID, element: u32, muted: bool) -> bool {
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_DEVICE_PROPERTY_MUTE,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_OUTPUT,
        m_element: element,
    };
    if unsafe { AudioObjectHasProperty(dev_id, &addr) } == 0 {
        return false;
    }
    let mut settable: u8 = 0;
    if unsafe { AudioObjectIsPropertySettable(dev_id, &addr, &mut settable) } != 0 || settable == 0
    {
        return false;
    }
    let val: u32 = if muted { 1 } else { 0 };
    unsafe {
        AudioObjectSetPropertyData(
            dev_id,
            &addr,
            0,
            ptr::null(),
            size_of::<u32>() as u32,
            &val as *const u32 as *const c_void,
        ) == 0
    }
}

fn read_device_muted(dev_id: AudioObjectID) -> bool {
    read_mute_element(dev_id, 0)
        .or_else(|| read_mute_element(dev_id, 1))
        .unwrap_or(false)
}

pub fn has_audio_control() -> bool {
    default_output_device().is_some()
}

pub fn query_audio_state_json() -> Option<String> {
    let active_id = default_output_device()?;
    let active_uid = device_uid(active_id);
    let devices = list_output_devices();
    let vol_pct = read_device_volume_pct_opt(active_id).unwrap_or(50);
    let muted = read_device_muted(active_id);

    let mut json = String::with_capacity(128 + devices.len() * 80);
    json.push_str("{\"v\":");
    json.push_str(&vol_pct.to_string());
    json.push_str(",\"m\":");
    json.push_str(if muted { "true" } else { "false" });
    json.push_str(",\"a\":\"");
    json.push_str(&escape_json(&active_uid));
    json.push_str("\",\"d\":[");
    for (idx, (_id, uid, name, kind)) in devices.iter().take(24).enumerate() {
        if idx > 0 {
            json.push(',');
        }
        json.push_str("{\"i\":\"");
        json.push_str(&escape_json(uid));
        json.push_str("\",\"n\":\"");
        json.push_str(&escape_json(name));
        json.push_str("\",\"t\":\"");
        json.push_str(kind);
        json.push_str("\"}");
    }
    json.push_str("]}");
    Some(json)
}

pub fn set_audio_device(device_id: &str) -> bool {
    let trimmed = device_id.trim();
    if trimmed.is_empty() {
        return false;
    }
    let devices = list_output_devices();
    let target_id = devices
        .iter()
        .find(|(_, uid, _, _)| uid == trimmed)
        .map(|(id, _, _, _)| *id)
        .or_else(|| {
            trimmed
                .parse::<AudioObjectID>()
                .ok()
                .filter(|&id| id != 0 && device_has_output_streams(id))
        });
    let Some(target_id) = target_id else {
        return false;
    };
    let addr = AudioObjectPropertyAddress {
        m_selector: K_AUDIO_HARDWARE_PROPERTY_DEFAULT_OUTPUT_DEVICE,
        m_scope: K_AUDIO_OBJECT_PROPERTY_SCOPE_GLOBAL,
        m_element: K_AUDIO_OBJECT_PROPERTY_ELEMENT_MAIN,
    };
    unsafe {
        AudioObjectSetPropertyData(
            K_AUDIO_OBJECT_SYSTEM_OBJECT,
            &addr,
            0,
            ptr::null(),
            size_of::<AudioObjectID>() as u32,
            &target_id as *const AudioObjectID as *const c_void,
        ) == 0
    }
}

pub fn set_audio_volume(volume_pct: u8, mute_mode: u8) -> bool {
    let Some(dev_id) = default_output_device() else {
        return false;
    };
    let mut ok = true;
    if volume_pct <= 100 {
        let scalar = (volume_pct as f32) / 100.0;
        let wrote = write_volume_prop(dev_id, K_AUDIO_HARDWARE_SERVICE_VIRTUAL_MAIN_VOLUME, 0, scalar)
            || write_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 0, scalar)
            || {
                let l = write_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 1, scalar);
                let r = write_volume_prop(dev_id, K_AUDIO_DEVICE_PROPERTY_VOLUME_SCALAR, 2, scalar);
                l || r
            };
        ok &= wrote;
    }
    if mute_mode != AUDIO_MUTE_KEEP {
        let currently_muted = read_device_muted(dev_id);
        let target_muted = match mute_mode {
            AUDIO_MUTE_SET => true,
            AUDIO_MUTE_UNSET => false,
            AUDIO_MUTE_TOGGLE => !currently_muted,
            _ => return ok,
        };
        // Skip writing mute when unmuting an already-unmuted device (many Bluetooth/USB outputs
        // expose volume without a settable mute property).
        if !(mute_mode == AUDIO_MUTE_UNSET && !currently_muted) {
            let wrote_main = write_mute_element(dev_id, 0, target_muted);
            if !wrote_main {
                let l = write_mute_element(dev_id, 1, target_muted);
                let r = write_mute_element(dev_id, 2, target_muted);
                ok &= l || r;
            }
        }
    }
    ok
}

pub fn step_volume(delta_pct: i16) -> bool {
    let Some(dev_id) = default_output_device() else {
        return false;
    };
    let Some(cur) = read_device_volume_pct_opt(dev_id) else {
        return false;
    };
    let next = (cur as i16 + delta_pct).clamp(0, 100) as u8;
    let mute_mode = if delta_pct > 0 && read_device_muted(dev_id) {
        AUDIO_MUTE_UNSET
    } else {
        AUDIO_MUTE_KEEP
    };
    set_audio_volume(next, mute_mode)
}
