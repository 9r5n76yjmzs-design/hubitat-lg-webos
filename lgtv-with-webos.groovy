/**
 * LGTV with webOS
 *
 * Maintained by Michael Dailous for webOS TV 23 and later.
 * Originally developed by Dan Danache.
 *
 * @see https://github.com/9r5n76yjmzs-design/hubitat-lg-webos
 */
import com.hubitat.app.ChildDeviceWrapper

import groovy.json.JsonBuilder
import groovy.transform.CompileStatic
import groovy.transform.Field

import hubitat.device.HubAction
import hubitat.device.Protocol

@Field static final String DRIVER_NAME = 'LGTV with webOS'
@Field static final String DRIVER_VERSION = '2.0.3'

@Field static final List<String> PICTURE_MODES = ['cinema', 'eco', 'expert1', 'expert2', 'game', 'normal', 'photo', 'sports', 'technicolor', 'vivid', 'hdrEffect', 'filmMaker', 'hdrCinema']
@Field static final List<String> SOUND_MODES = ['aiSoundPlus', 'aiSound', 'standard', 'news', 'music', 'movie', 'sports', 'game']
@Field static final List<String> SOUND_OUTPUT = ['tv_speaker', 'external_arc', 'external_optical', 'bt_soundbar', 'mobile_phone', 'lineout', 'headphone', 'tv_speaker_bluetooth']
@Field static final Integer MAX_FAST_PING = 20
@Field static final Integer PROBE_TIMEOUT_SECONDS = 3
@Field static final String SW_INFO_URI = 'ssap://com.webos.service.update/getCurrentSWInformation'
@Field static final String CURRENT_CHANNEL_URI = 'ssap://tv/getCurrentChannel'
@Field static final String SW_INFO_NOTE = 'firmware version not readable'
@Field static final String NOT_LIVE_TV_NOTE = 'not watching Live TV'
// Activities the TV doesn't list itself (app ID → label).
@Field static final Map<String, String> BUILT_IN_ACTIVITIES = ['com.webos.app.home':'Home', 'com.webos.app.livetv':'Live TV', 'com.webos.app.miracast':'Miracast']
// How long Start Activity waits for the TV's lists before trying an unknown activity again.
@Field static final Integer ACTIVITY_RETRY_SECONDS = 5
// Least privilege: only the permissions this driver's commands and status reports use. Permissions are
// granted at pairing, so a TV paired by an earlier version keeps its broader grant until it is paired again
// (clear the Pairing key preference and save). Not requested any more, because nothing here uses them:
// recording and timers, channel editing (skip, block, delete, group, scan, favorites), Bluetooth, user info,
// storage devices, program info, content state, current time, country, launcher channels, set-top box
// control, and the ACR (viewing-analytics) token.
@Field static final List<String> PAIRING_PERMISSIONS = [
    'LAUNCH', 'LAUNCH_WEBAPP', 'APP_TO_APP', 'CLOSE', 'TEST_OPEN', 'TEST_PROTECTED',  // apps, browser, media player
    'CONTROL_AUDIO',                                                                   // volume and mute
    'CONTROL_DISPLAY', 'CONTROL_TV_SCREEN', 'CONTROL_TV_STANBY',                        // screen on/off, screen saver
    'CONTROL_POWER', 'CONTROL_TV_POWER', 'READ_POWER_STATE',                            // power and screen state
    'CONTROL_INPUT_JOYSTICK', 'CONTROL_MOUSE_AND_KEYBOARD', 'CONTROL_INPUT_TEXT',       // TV Remote child device
    'CONTROL_INPUT_MEDIA_PLAYBACK',                                                    // play, pause, stop
    'CONTROL_INPUT_TV', 'READ_CURRENT_CHANNEL', 'READ_TV_CHANNEL_LIST',                // Live TV channels
    'READ_APP_STATUS', 'READ_RUNNING_APPS', 'READ_INSTALLED_APPS', 'READ_INPUT_DEVICE_LIST', // activities
    'READ_SETTINGS', 'READ_NETWORK_STATE', 'READ_UPDATE_INFO',                         // picture/sound, MAC, firmware
    'CONTROL_WOL',                                                                     // enable Wake on LAN
    'WRITE_NOTIFICATION_TOAST'                                                         // notifications
]

metadata {
    definition(name:DRIVER_NAME, namespace:'dailous', author:'Michael Dailous', importUrl:'https://raw.githubusercontent.com/9r5n76yjmzs-design/hubitat-lg-webos/main/lgtv-with-webos.groovy') {
        capability 'Actuator'
        capability 'Initialize'
        capability 'Refresh'
        capability 'Switch'
        capability 'AudioVolume'
        capability 'TV'
        capability 'Notification'
        capability 'MediaController'
        capability 'MediaTransport'
        capability 'ImageCapture'
        capability 'SpeechSynthesis'

        attribute 'websocket', 'enum', ['connecting', 'online', 'offline']
        attribute 'channelName', 'string'
        attribute 'screen', 'enum', ['on', 'off', 'standby', 'screensaver']
        attribute 'pictureBrightness', 'number'
        attribute 'pictureContrast', 'number'
        attribute 'pictureColor', 'number'
        attribute 'pictureBacklight', 'number'
        attribute 'pictureMode', 'enum', PICTURE_MODES
        attribute 'soundOutput', 'enum', SOUND_OUTPUT
        attribute 'soundMode', 'enum', SOUND_MODES
        attribute 'pingInterval', 'number'
    }

    command 'deviceNotification', [
        [name:'Text*', type:'STRING', description:'Notification text*'],
        [name:'Type', type:'ENUM', description:'Notification type', constraints:['Toast - Goes away after few seconds', 'Alert - Stays on screen until dismissed']]
    ]
    command 'setChannel', [[name:'Channel number*', type:'STRING']]
    command 'screenOn'
    command 'screenOff'
    command 'setPicture', [
        [name:'Brightness', type:'NUMBER', description:'Picture brightness (1 to 100)'],
        [name:'Contrast', type:'NUMBER', description:'Picture contrast (1 to 100)'],
        [name:'Color', type:'NUMBER', description:'Picture color (1 to 100)'],
        [name:'Backlight', type:'NUMBER', description:'Picture backlight (1 to 100)'],
        [name:'Mode', type:'ENUM', description:'Select picture mode', constraints:PICTURE_MODES.sort()]
    ]
    command 'setPingInterval', [[name:'Interval*', type:'NUMBER', description:'How often to check if the TV was turned on using the remote (in minutes, 0=disabled)']]
    command 'setSoundOutput', [[name:'Output*', type:'ENUM', description:'Select sound output', constraints:SOUND_OUTPUT.sort()]]
    command 'startVideo', [[name:'URL*', type:'STRING', description:'URL of video file to play']]
    command 'startWebPage', [[name:'URL*', type:'STRING', description:'URL to open in Web Browser']]
    command 'screenSaverOn'
    command 'screenSaverOff'
    command 'pushRemoteButtons', [[name:'TV Remote buttons sequence <a href="https://github.com/9r5n76yjmzs-design/hubitat-lg-webos/blob/main/README.md#tv-remote-control" target="_blank" rel="noopener noreferrer" title="Learn more about this">📖</a> *', type:'STRING']]

    preferences {
        // No remote images here: opening the preferences page shouldn't make the browser contact another site.
        input(
            name:'helpInfo', type:'hidden',
            title:"""
            <div>
                LGTV with webOS <small>v${DRIVER_VERSION}</small><br>
                <small><div>
                • <a href="https://github.com/9r5n76yjmzs-design/hubitat-lg-webos/blob/main/README.md" target="_blank" rel="noopener noreferrer">driver details</a><br>
                • <a href="https://github.com/9r5n76yjmzs-design/hubitat-lg-webos/issues" target="_blank" rel="noopener noreferrer">questions and issues</a><br>
                </div></small>
            </div>
            """
        )
        input(
            name:'logLevel', type:'enum', title:'Log verbosity', required:true,
            description: 'Choose the messages that appear in the "Logs" section',
            options: [
                '1' : 'Debug - log everything',
                '2' : 'Info - log important events',
                '3' : 'Warning - log events that require attention',
                '4' : 'Error - log errors'
            ],
            defaultValue: '2'
        )
        input(
            name:'ipAddr', type:'string', title:'IP address', required:true,
            description: 'Enter the TV\'s IPv4 address, for example 192.168.1.50'
        )
        input(
            name:'useSSL', type:'bool', title:'Enable SSL', required:true,
            description:'Enable SSL when connecting to the TV websocket',
            defaultValue:true
        )
        input(
            name:'simulateRemote', type:'bool', title:'Simulate TV Remote', required:true,
            description:'Allows you to simulate TV Remote button pushes (creates a child device)',
            defaultValue:false
        )
        input(
            name:'clientKey', type:'password', title:'Pairing key',
            description:'Filled in automatically when the TV accepts pairing. Clear it and save to pair again. Keep it private: it lets anything on your network control the TV.'
        )
    }
}

// Called when the device is first added
void installed() {
    log_warn 'Installing device ...'

    // Init state
    utils_sendEvent name:'switch', value:'off', descriptionText:'Power initialized to off', type:'digital'
    utils_sendEvent name:'websocket', value:'offline', descriptionText:'Websocket initialized to offline', type:'digital'
    setPingInterval 5
}

// Called when the "Save Preferences" button is clicked
void updated(boolean auto = false) {
    log_info "Saving preferences${auto ? ' (auto)' : ''} ..."

    // Ask for the firmware version again: a TV update may now allow it. Retry saving the pairing key too.
    if (!auto) {
        state.remove 'swInfoUnavailable'
        state.remove 'pkMoveAttempts'
    }

    if (logLevel == null) {
        logLevel = '2'
        device.updateSetting 'logLevel', [value:logLevel, type:'enum']
    }
    if (logLevel == '1') runIn 1800, 'logsOff'
    log_info "🛠️ Log verbosity = ${logLevel}"

    utils_migratePairingKey()
    utils_schedulePing()

    // Update device network Id. Only a plain IPv4 address is accepted, so commands can't be sent to another host.
    if (ipAddr != null) {
        if (utils_isIPv4(ipAddr)) {
            device.deviceNetworkId = ipAddr.trim().tokenize('.').collect { String.format('%02X', it.toInteger()) }.join()
            connect()
            log_info "🛠️ IP address = ${ipAddr.trim()}"
        } else {
            log_error "🛠️ '${ipAddr}' is not an IPv4 address (for example 192.168.1.50); not connecting"
        }
    }

    if (useSSL == null) {
        useSSL = true
        device.updateSetting 'useSSL', [value:useSSL, type:'bool']
    }
    log_info "🛠️ Enable SSL = ${useSSL}"

    if (simulateRemote == null) {
        simulateRemote = false
        device.updateSetting 'simulateRemote', [value:simulateRemote, type:'bool']
    }
    log_info "🛠️ Simulate TV Remote = ${simulateRemote}"
    ChildDeviceWrapper childDevice = getChildDevice "${device.deviceNetworkId}-Remote"
    if (simulateRemote) {
        childDevice = childDevice ?: addChildDevice('dailous', 'LGTV Remote', "${device.deviceNetworkId}-Remote", [name:'LGTV Remote', label:"${device.displayName} - Remote", isComponent:true])
        log_info "🛠️ TV Remote child device = ${childDevice}"
    } else {
        if (childDevice) {
            log_debug "🛠️ Removing child device ${childDevice} ..."
            deleteChildDevice "${device.deviceNetworkId}-Remote"
        }
    }
}
void setPingInterval(BigDecimal pingInterval) {
    if (pingInterval < 0) {
        log_error("Invalid ping interval specified: ${pingInterval} minutes")
        return
    }

    // Update attribute
    int newValue = pingInterval.toInteger()
    utils_sendEvent name:'pingInterval', value:newValue, unit:'minute', descriptionText:"Ping interval is ${newValue} min ${newValue == 0 ? ' (disabled)' : ''}", type:'digital'

    // Schedule periodic device ping
    unschedule('pingDevice')
    if (newValue == 0) return
    schedule "0 0/${newValue} * ? * * *", 'pingDevice'

    // Ping right now
    pingDevice()
}
// Re-creates the probe schedule from the pingInterval attribute (5 minutes if it was never set). The schedule used to
// be created only on install and by Set Ping Interval, so once it was gone nothing brought it back, and turning the TV
// on with the remote was never noticed (#11). It was probably lost when the device was switched to the 2.0.0 driver
// (new namespace). Runs when the hub starts and on Save Preferences.
private void utils_schedulePing() {
    def current = device.currentValue('pingInterval', true)
    setPingInterval(current == null ? 5 : (current as BigDecimal))
}
void pingDevice() {
    if (state.pk) utils_migratePairingKey()
    if (!utils_isIPv4(ipAddr) || "${device.currentValue('websocket', true)}" == 'online') return
    log_debug "Probing ${ipAddr} ..."
    probeDevice([source:'scheduled'])
}

// Reachability probe: an HTTP(S) GET to the TV's websocket port replaces ICMP ping, so detection
// only needs the port the driver already uses (no ICMP allow rule required).
private void probeDevice(Map data) {
    if (!utils_isIPv4(ipAddr)) return
    String uri = useSSL ? "https://${ipAddr.trim()}:3001/" : "http://${ipAddr.trim()}:3000/"
    log_debug "DIAG PROBE start source=${data.source} retry=${data.currentRetry ?: 0} uri=${uri}"
    // Certificate not verified (self-signed TV); the probe sends no data, it only checks for an answer. See SECURITY.md.
    asynchttpGet('probeResponse', [uri:uri, timeout:PROBE_TIMEOUT_SECONDS, ignoreSSLIssues:true], data)
}
void probeResponse(response, Map data) {
    Integer status = null
    String error = null
    try { status = response.getStatus() } catch (e) { }
    try { if (response.hasError()) error = response.getErrorMessage() } catch (e) { }
    boolean reachable = utils_isProbeReachable(status, error)
    log_debug "DIAG PROBE result source=${data?.source} retry=${data?.currentRetry ?: 0} status=${status} error=${error ?: 'none'} reachable=${reachable}"

    // pingDevice only probes while the websocket isn't online, so a reachable TV always needs a connection, even if
    // switch still says 'on'. That happens when the network drops (e.g. a gateway reboot) while the TV stays on (#13).
    if (reachable) connect()

    // Fast probing: schedule the next attempt only after this one finished, so requests never overlap
    if (data?.source == 'fast') runIn 1, 'fastPing', [data:[currentRetry:data.currentRetry]]
}
private boolean utils_isProbeReachable(Integer status, String error) {
    // Any answer from the TV's server (even an HTTP or TLS error) means it is up.
    // Only "nobody answered" failures count as unreachable.
    // TODO: refine after observing real DIAG PROBE results on the hub (timeout vs refused vs HTTP error).
    if (status == 408) return false
    if (error && error ==~ /(?is).*(timed out|timeout|refused|unreachable|no route|host is down).*/) return false
    return status != null || error != null
}
void logsOff() {
    log_info '⏲️ Automatically reverting log level to "Info"'
    device.updateSetting 'logLevel', [value:'2', type:'enum']
}

// ===================================================================================================================
// Implement Capabilities
// ===================================================================================================================

// capability.Initialize
// This method will run when the hub starts
void initialize() {
    state.lastTx = 0
    state.lastRx = 0
    utils_migratePairingKey()
    utils_schedulePing()
    connect(true)
}

// capability.Refresh
void refresh() {
    log_debug '🎬 Refreshing device state ...'

    // We also have subscription for this values
    utils_sendMessage([type:'request', uri:'ssap://audio/getVolume'])
    utils_sendMessage([type:'request', uri:CURRENT_CHANNEL_URI])

    // These values rarely change, so we only request them on demand
    // Skipped once the TV has refused it (401), so the refusal isn't logged as an error on every refresh
    if (!state.swInfoUnavailable) utils_sendMessage([type:'request', uri:SW_INFO_URI])
    utils_sendMessage([type:'request', uri:'ssap://settings/getSystemSettings', payload:[category:'network', keys: ['deviceName']]])
    utils_sendMessage([type:'request', uri:'ssap://config/getConfigs', payload:[configNames:['tv.nyx.*']]])
    utils_sendMessage([type:'request', uri:'ssap://com.webos.service.connectionmanager/getinfo'])

    // https://github.com/JPersson77/LGTVCompanion/blob/master/Docs/Commandline.md
    // https://github.com/chros73/bscpylgtv/blob/master/docs/available_settings_CX.md
    //utils_sendMessage([type:'request', uri:'ssap://settings/getSystemSettings', payload:[category:'sound', keys: ['soundMode']]])
    //utils_sendMessage([type:'request', uri:'ssap://config/getConfigs', payload:[configNames:['audio.*']]])
}

// capability.Switch
void on() {
    log_debug '🎬 Powering on ...'
    util_wakeOnLan getDataValue('wifiMacAddress')
    util_wakeOnLan getDataValue('wiredMacAddress')
    if (utils_isIPv4(ipAddr)) util_wakeOnLan getMACFromIP(ipAddr.trim())

    // Start fast probing the TV for a maximum of MAX_FAST_PING times
    runIn 1, 'fastPing', [data:[currentRetry:0]]
}
private void fastPing(Map data) {
    int currentRetry = (data?.currentRetry ?: 0) + 1
    if (!utils_isIPv4(ipAddr) || "${device.currentValue('switch', true)}" == 'on' || currentRetry > MAX_FAST_PING) {
        log_debug 'Fast probe terminated'
        return
    }

    // Keep fast-probing (rescheduled from probeResponse) until switch changes to 'on' or MAX_FAST_PING limit is reached
    log_debug "Fast probing ${ipAddr}: ${currentRetry} / ${MAX_FAST_PING} ..."
    probeDevice([source:'fast', currentRetry:currentRetry])
}
void off() {
    log_debug '🎬 Powering off ...'
    utils_sendMessage([type:'request', uri:'ssap://system/turnOff'])
    utils_sendEvent name:'switch', value:'off', descriptionText:'Power is off', type:'digital'
}

// capability.AudioVolume
void mute() {
    log_debug '🎬 Muting sound ...'
    utils_sendMessage([type:'request', uri:'ssap://audio/setMute', payload:[mute:true]])
}
void unmute() {
    log_debug '🎬 Unmuting sound ...'
    utils_sendMessage([type:'request', uri:'ssap://audio/setMute', payload:[mute:false]])
}
void volumeUp() {
    log_debug '🎬 Raising volume ...'
    utils_sendMessage([type:'request', uri:'ssap://audio/volumeUp'])
}
void volumeDown() {
    log_debug '🎬 Lowering volume ...'
    utils_sendMessage([type:'request', uri:'ssap://audio/volumeDown'])
}
void setVolume(String level) { setVolume Integer.parseInt(level) }
void setVolume(BigDecimal level) {
    log_debug "🎬 Setting volume to ${level}% ..."
    if (level < 0 || level > 100) return
    utils_sendMessage([type:'request', uri:'ssap://audio/setVolume', payload:[volume:level]])
}

// capability.TV
void channelUp() {
    log_debug '🎬 Changing channel up ...'
    utils_sendMessage([type:'request', uri:'ssap://tv/channelUp'])
}
void channelDown() {
    log_debug '🎬 Changing channel down ...'
    utils_sendMessage([type:'request', uri:'ssap://tv/channelDown'])
}

// capability.Notification
void deviceNotification(String text, String type = 'Toast') {
    log_debug "🎬 Sending ${type} notification ..."
    if (type.startsWith('Alert') || text.startsWith('!')) {
        utils_sendMessage([type:'request', uri:'ssap://system.notifications/createAlert', payload:[message:text.replaceAll('^!', ''), buttons:[[label:'Dismiss']]]])
    } else {
        utils_sendMessage([type:'request', uri:'ssap://system.notifications/createToast', payload:[message:text]])
    }
}

// capability.MediaController
void getAllActivities() {
    log_debug '🎬 Getting all activities ...'

    // The TV answers with two lists, inputs and apps. Each is kept in its own state value and replaced only when
    // its answer arrives, so the activities never go missing while waiting and one answer can't overwrite the other.
    utils_sendMessage([type:'request', uri:'ssap://tv/getExternalInputList'])
    utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/listLaunchPoints'])
}
void getCurrentActivity() {
    log_debug '🎬 Getting current activity ...'
    utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/getForegroundAppInfo'])
}
void startActivity(String activityname) {
    String appId = utils_activityAppId(activityname)
    if (!appId) {
        // Not in the TV's lists: get them again, then try once more. A name is never sent to the TV as an app ID.
        log_info "🎬 '${activityname}' is not in the TV's activity list; getting the list again before starting it"
        getAllActivities()
        runIn ACTIVITY_RETRY_SECONDS, 'retryStartActivity', [data:[name:activityname]]
        return
    }
    utils_launchActivity(activityname, appId)
}
void retryStartActivity(Map data) {
    String name = data?.name as String
    String appId = utils_activityAppId(name)
    if (!appId) {
        log_warn "🎬 Not starting '${name}': the TV doesn't list it. Check the name, or run Get All Activities while the TV is on"
        return
    }
    utils_launchActivity(name, appId)
}
private void utils_launchActivity(String name, String appId) {
    log_debug "🎬 Starting activity: [${name}] (${appId}) ..."
    utils_sendMessage([type:'request', uri:'ssap://system.launcher/launch', payload:[id:appId]])
}

// capability.MediaTransport
void play() {
    log_debug '🎬 Play ...'
    utils_sendMessage([type:'request', uri:'ssap://media.controls/play'])
    utils_sendEvent name:'transportStatus', value:'playing', descriptionText:'Media transport status is playing', type:'digital'
}
void pause() {
    log_debug '🎬 Pause ...'
    utils_sendMessage([type:'request', uri:'ssap://media.controls/pause'])
    utils_sendEvent name:'transportStatus', value:'paused', descriptionText:'Media transport status is paused', type:'digital'
}
void stop() {
    log_debug '🎬 Stop ...'
    utils_sendMessage([type:'request', uri:'ssap://media.controls/stop'])
    utils_sendEvent name:'transportStatus', value:'stopped', descriptionText:'Media transport status is stopped', type:'digital'
}

// capability.ImageCapture
void take() {
    log_debug '🎬 Taking a screenshot ...'
    utils_sendMessage([type:'request', uri:'ssap://tv/executeOneShot', payload:[path:'/tmp/capture.jpg', method:'DISPLAY', format:'JPG']])
}

// capability.SpeechSynthesis
void speak(String text, BigDecimal volume = null, String voice = null) {
    log_debug "🎬 Speaking text [${text}] ..."
    Map result = textToSpeech(text, voice)
    log_debug "Sending TTS file ${result} ..."
    // utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/open', payload:[target:result.uri, mime:'audio/mp3']])
    utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/launch', payload:[
        id: utils_activities().find { it.value == 'Media Player' || it.value == 'Music' }?.key ?: 'com.webos.app.mediadiscovery',
        params: [payload: [[
            fullPath:result.uri, mediaType:'MUSIC', deviceType:'DMR', lastPlayPosition:0,
            fileName: "Message from ${location.hub.name}",
            thumbnail: "http://${location.hub.localIP}/ui2/images/apple-touch-icon.png",
            dlnaInfo: [
                protocolInfo: 'http-get:*:audio/mpeg:DLNA.ORG_PN=MP3;DLNA.ORG_OP=01;DLNA.ORG_FLAGS=01500000000000000000000000000000',
                contentLength: '-1',
                duration: result.duration,
                opVal: 1,
                flagVal: 0,
                cleartextSize: '-1'
            ]
        ]]]
    ]])
}

// ===================================================================================================================
// Implement custom commands
// ===================================================================================================================
void setChannel(String channel) {
    log_debug "🎬 Changing channel to [${channel}] ..."
    utils_sendMessage([type:'request', uri:'ssap://tv/openChannel', payload:[channelNumber:channel]])
}
void screenOn() {
    log_debug '🎬 Turning screen on ...'
    utils_sendMessage([type:'request', uri:'ssap://com.webos.service.tvpower/power/turnOnScreen', payload:[standbyMode:'active']])
}
void screenOff() {
    log_debug '🎬 Turning screen off ...'
    utils_sendMessage([type:'request', uri:'ssap://com.webos.service.tvpower/power/turnOffScreen', payload:[standbyMode:'active']])
}
void setPicture(BigDecimal brightness, BigDecimal contrast = null, BigDecimal color = null, BigDecimal backlight = null, String mode = null) {
    log_debug "🎬 Setting picture to: brightness=${brightness}, contrast=${contrast}, color=${color}, backlight=${backlight}, mode=${mode}] ..."
    Map<String, String> settings = [:]
    if (brightness && brightness >= 1 && brightness <= 100) settings.put 'brightness', brightness.intValue().toString()
    if (contrast && contrast >= 1 && contrast <= 100) settings.put 'contrast', contrast.intValue().toString()
    if (color && color >= 1 && color <= 100) settings.put 'color', color.intValue().toString()
    if (backlight && backlight >= 1 && backlight <= 100) settings.put 'backlight', backlight.intValue().toString()
    if (mode) settings.put 'pictureMode', mode
    if (settings.size() > 0) utils_sendMessage([type:'request', uri:'ssap://settings/setSystemSettings', payload:[category:'picture', settings:settings]])
}
void setSoundOutput(String output) {
    log_debug "🎬 Setting sound output to: [${output}] ..."
    utils_sendMessage([type:'request', uri:'ssap://settings/setSystemSettings', payload:[category:'sound', settings: [soundOutput:output]]])
    //utils_sendMessage([type:'request', uri:'com.webos.service.apiadapter/audio/changeSoundOutput', payload:[output:output]]])
}
void startVideo(String url) {
    if (!utils_isWebUrl(url)) {
        log_error "🎬 Not playing '${url}': only http:// and https:// links are allowed"
        return
    }
    url = url.trim()
    log_debug "🎬 Playing video file: [${url}]..."

    // https://gist.github.com/aabytt/bddbb1bcf031a050d89a89aeee3a6737#playling-a-link-with-standard-lg-webos-player
    utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/launch', payload:[
        id: utils_activities().find { it.value == 'Media Player' || it.value == 'Photo & Video' }?.key ?: 'com.webos.app.mediadiscovery',
        params: [payload: [[fullPath:url, mediaType:'VIDEO', deviceType:'DMR', lastPlayPosition:0]]]
    ]])
}
void startWebPage(String url) {
    if (!utils_isWebUrl(url)) {
        log_error "🎬 Not opening '${url}': only http:// and https:// links are allowed"
        return
    }
    url = url.trim()
    log_debug "🎬 Opening web page: [${url}]..."
    utils_sendMessage([type:'request', uri:'ssap://com.webos.applicationManager/launch', payload:[
        id: 'com.webos.app.browser',
        params: [target:url]
    ]])
}
void screenSaverOn() {
    log_debug '🎬 Starting screen saver ...'
    utils_sendMessage([type:'request', uri:'ssap://system.launcher/launch', payload:[id:'com.webos.app.screensaver']])
}
void screenSaverOff() {
    log_debug '🎬 Stopping screen saver ...'
    utils_sendMessage([type:'request', uri:'ssap://system.launcher/close', payload:[id:'com.webos.app.screensaver']])
}
void pushRemoteButtons(String buttonSequence) {
    if (!simulateRemote) {
        log_info 'The "Simulate TV Remote" option is currently disabled in the "Preferences" tab'
        state.remove 'remoteButtonSequence'
        return
    }
    if ("${device.currentValue('switch', true)}" != 'on') {
        log_info 'Cannot push TV Remote buttons as device is not switched on'
        state.remove 'remoteButtonSequence'
        return
    }

    log_debug "🎬 Pushing TV Remote buttons: ${buttonSequence} ..."
    state.remoteButtonSequence = buttonSequence.toUpperCase()
    utils_sendMessage([type:'request', uri:'ssap://com.webos.service.networkinput/getPointerInputSocket'])
}

// ===================================================================================================================
// Websocket helpers
// ===================================================================================================================

void connect(boolean force = false) {
    if (!utils_isIPv4(ipAddr)) {
        log_warn 'Device IPv4 address not set in Preferences tab. Make sure you are using DHCP reservation for the TV\'s IP address!'
        return
    }

    // A connection is already in progress
    if (!force && "${device.currentValue('websocket', true)}" == 'connecting') {

        // Don't start a new connection if websocket status is in 'connecting' state for less than 25 seconds
        int timeoutIn = state.containsKey('lastWx') ? state.lastWx + 25000 - now() : 0
        if (timeoutIn > 0) {
            log_debug "✋ Another connection is already in progress; it will time out in ${timeoutIn/1000} seconds"
            return
        }
    }

    log_debug "▲ Connecting to ${ipAddr} ${force ? '(forced) ' : ''}..."
    disconnect()
    // The TV's certificate is self-signed and Hubitat can't pin it, so it isn't verified. See SECURITY.md.
    interfaces.webSocket.connect(useSSL ? "wss://${ipAddr.trim()}:3001/" : "ws://${ipAddr.trim()}:3000/", headers: ['Content-Type': 'application/json'], ignoreSSLIssues: true)

    // Update "websocket" attribute
    utils_sendEvent name:'websocket', value:'connecting', descriptionText:'Websocket is connecting', type:'digital'
    state.lastWx = now()
}
void disconnect() {
    try { interfaces.webSocket.close() } catch (e) { }
}
void register() {
    // Read the key before migrating: a setting changed in this run may not be visible until the next one
    String key = utils_pairingKey()
    utils_migratePairingKey()
    if (key) {
        utils_sendMessage([type:'register', payload:['client-key':key]], false)
        return
    }

    utils_sendMessage([
        type: 'register',
        payload: [
            pairingType: 'PROMPT',
            manifest: [
                appVersion: '1.1',
                manifestVersion: 1,
                permissions: PAIRING_PERMISSIONS
            ]
        ]
    ], false)
}
void subscribe(Map data = false) {

    // Setup subscriptions
    utils_sendMessage([type:'subscribe', uri:'ssap://audio/getStatus'])
    utils_sendMessage([type:'subscribe', uri:CURRENT_CHANNEL_URI])
    utils_sendMessage([type:'subscribe', uri:'ssap://com.webos.applicationManager/getForegroundAppInfo'])
    utils_sendMessage([type:'subscribe', uri:'ssap://com.webos.media/getForegroundAppInfo'])
    utils_sendMessage([type:'subscribe', uri:'ssap://com.webos.service.tvpower/power/getPowerState'])
    utils_sendMessage([type:'subscribe', uri:'ssap://settings/getSystemSettings', payload:[category:'picture', keys:['brightness', 'contrast', 'color', 'backlight', 'pictureMode']]])
    utils_sendMessage([type:'subscribe', uri:'ssap://settings/getSystemSettings', payload:[category:'sound', keys:['soundMode', 'soundOutput']]])

    if (data.firstTime) {

        // Enable Wake on LAN
        log_debug '🎬 Enabling Wake On LAN (WOL) ...'
        utils_sendMessage([type:'request', uri:'ssap://settings/setSystemSettings', payload:[category:'network', settings: [wolwowlOnOff:'true']]], false)

        // Send a notification on TV
        deviceNotification "<b>Mesage from ${location.hub.name}</b><br>Well done! Configuration is now complete 👍"
    }
}

// ===================================================================================================================
// Websocket callback
// ===================================================================================================================

void webSocketStatus(String message) {
    log_debug "▶ webSocketStatus(${message})"

    String websocket = utils_parseStatus message

    // If websocket just opened, say hello (skip state checks)
    if (websocket == 'online') {
        utils_sendMessage([type:'hello', id:'hello'], false)
        return
    }

    // Update "websocket" attribute
    utils_sendEvent name:'websocket', value:websocket, descriptionText:"Websocket is ${websocket}", type:'physical'
}
void parse(String description) {
    // Saving new driver code doesn't run updated() or initialize(), so a key saved by an earlier version is also
    // moved here, on the first message from the TV.
    if (state.pk) utils_migratePairingKey()

    // Avoid logging raw messages: registration responses may include persistent client keys.
    state.lastRx = now()

    Map msg = parseJson(description)
    String responseId = msg.id?.toString()
    Map pending = state.diagnosticRequests instanceof Map ? state.diagnosticRequests : [:]
    Map requestInfo = responseId ? pending[responseId] : null
    if (msg.type == 'error') {
        String note = utils_knownErrorNote(msg, requestInfo)
        log_debug "DIAG RX error id=${responseId ?: 'none'} request=${requestInfo?.uri ?: requestInfo?.type ?: 'unmatched'} code=${msg.error ?: msg.payload?.errorCode ?: 'unspecified'}${note ? " (expected: ${note})" : ''}"
    } else if (msg.type == 'response' && requestInfo) {
        log_debug "DIAG RX response id=${responseId} request=${requestInfo.uri ?: requestInfo.type} result=${msg.payload?.returnValue}"
    } else if (msg.type == 'registered') {
        log_debug 'DIAG RX registered (client key redacted)'
    } else {
        log_debug "DIAG RX type=${msg.type ?: 'unknown'} id=${responseId ?: 'none'}"
    }
    if (responseId && msg.type in ['response', 'error', 'registered']) {
        pending.remove(responseId)
        state.diagnosticRequests = pending
    }
    String type = msg.payload?.callerId == 'secondscreen.client' || msg.payload?.callerId == 'com.webos.service.apiadapter' || now() - (state.lastTx ?: 0) < 2000 ? 'digital' : 'physical'

    // Empty reponse. Thanks for nothing!
    if (msg.payload.keySet().size() == 1 && (msg.payload.returnValue == true || msg.payload.subscription == true)) return

    switch (msg.type) {

        // TV sent an error message. Oh noes!
     case 'error':

            // Ignore unsupported config keys and TV bind fails
            if (msg.payload?.errorText?.startsWith('Some keys are not allowed') || msg.payload?.errorText?.startsWith('com.webos.service.utp/bind returns invalid result')) return

            // Live TV weird error
            if (msg.payload?.errorText ==~ /^broadcastId = .* is already closed$/) return

            // Service not supported on some (old) devices
            if (msg.error == '404 no such service or method') return

            // Some firmware refuses the firmware-version request to clients paired without a signed manifest.
            // It only fills the fwVersion data value, so note it once and stop asking. Other 401s stay errors.
            if (utils_knownErrorNote(msg, requestInfo) == SW_INFO_NOTE) {
                if (!state.swInfoUnavailable) log_info 'The TV does not allow reading its firmware version (401 insufficient permissions); fwVersion will not be updated'
                state.swInfoUnavailable = true
                return
            }

            // The TV answers the current-channel request with "500 Application error" when Live TV isn't the
            // input being watched. Say so once, until a channel is reported again, instead of logging an error.
            if (utils_knownErrorNote(msg, requestInfo) == NOT_LIVE_TV_NOTE) {
                if (!state.notWatchingLiveTv) log_info 'Not watching Live TV, so there is no current channel'
                state.notWatchingLiveTv = true
                return
            }

            log_error "▶ Received error message: ${msg.payload?.errorText ? msg.payload?.errorText : msg.error} [id=${responseId ?: 'none'}, request=${requestInfo?.uri ?: requestInfo?.type ?: 'unmatched'}]"
        return

        // Hello (request)
        case 'hello':
            log_debug '▶ Proper protocol has been observed. Starting authentication ...'

            // Ask for device information (required on WebOS 33.20.66+)
            // @see https://github.com/home-assistant-libs/aiowebostv/pull/501
            utils_sendMessage([type:'request', uri:'ssap://system/getSystemInfo'], false)
            return

        // Register (request)
        case 'registered':
            log_debug '▶ Authentication complete. Oh yeah!'

            // Update "websocket" and "switch" attributes
            utils_sendEvent name:'websocket', value:'online', descriptionText:'Websocket is online', type:'physical'
            utils_sendEvent name:'switch', value:'on', descriptionText:'Power is on', type:'physical'

            // Setup subscriptions
            runIn 1, 'subscribe', [data:[firstTime:!utils_pairingKey()]]
            utils_storePairingKey(msg.payload['client-key'] as String)

            // Auto-sync device state with Hubitat
            runIn 7, 'refresh'

            // Get the TV's inputs and apps again on every (re)connect, so Start Activity doesn't rely on an old list
            runIn 9, 'getAllActivities'
            return

        // TV sent a response to a command sent by us
        case 'response':
            Map payload = msg.payload
            switch (payload) {

                // ssap://audio/getStatus (subscription)
                case { contains it, [volumeStatus:null] }:
                    int volume = payload.volumeStatus.volume
                    String mute = payload.volumeStatus.muteStatus ? 'muted' : 'unmuted'
                    String soundOutput = payload.volumeStatus.soundOutput ?: ''
                    utils_sendEvent name:'volume', value:volume, unit:'%', descriptionText:"Sound volume is ${volume}%", type:type
                    utils_sendEvent name:'mute', value:mute, descriptionText:"Sound is ${mute}", type:type
                    utils_sendEvent name:'soundOutput', value:soundOutput, descriptionText:"Sound output is ${soundOutput}", type:type
                    return

                case { contains it, [mute:null, volume:null] }:
                    int volume = payload.volume
                    String mute = payload.mute ? 'muted' : 'unmuted'
                    utils_sendEvent name:'volume', value:volume, unit:'%', descriptionText:"Sound volume is ${volume}%", type:type
                    utils_sendEvent name:'mute', value:mute, descriptionText:"Sound is ${mute}", type:type
                    return

                // ssap://tv/getCurrentChannel (subscription)
                case { contains it, [channelNumber:null] }:
                    String channel = payload.channelNumber
                    String channelName = payload.channelName ?: 'unknown'
                    state.remove 'notWatchingLiveTv'
                    utils_sendEvent name:'channel', value:channel, descriptionText:"Channel is ${channel}", type:type
                    utils_sendEvent name:'channelName', value:channelName, descriptionText:"Channel name is ${channelName}", type:type
                    return

                // ssap://com.webos.applicationManager/getForegroundAppInfo (subscription)
                case { contains it, [appId:'', processId:'', windowId:''] }:
                    utils_sendEvent name:'switch', value:'off', descriptionText:'Power is off', type:type
                    utils_sendEvent name:'currentActivity', value:'off', descriptionText:"Current activity is off", type:type
                    disconnect()
                    return

                case { contains it, [appId:null] }:
                    utils_sendEvent name:'switch', value:'on', descriptionText:'Power is on', type:type
                    Map<String, String> known = utils_activities()
                    String currentActivity = known[payload.appId as String] ?: payload.appId?.toString() ?: 'unknown'
                    log_debug "DIAG foreground appId=${payload.appId ?: 'none'} mappedActivity=${currentActivity} knownActivities=${known.size()}"
                    utils_sendEvent name:'currentActivity', value:currentActivity, descriptionText:"Current activity is ${currentActivity}", type:type
                    return

                // ssap://settings/getSystemSettings (subscription)
                case { contains it, [category:'picture'] }:
                    String pictureBrightness = payload.settings?.brightness ?: ''
                    String pictureContrast = payload.settings?.contrast ?: ''
                    String pictureColor = payload.settings?.color ?: ''
                    String pictureBacklight = payload.settings?.backlight ?: ''
                    String pictureMode = payload.settings?.pictureMode ?: ''
                    utils_sendEvent name:'pictureBrightness', value:pictureBrightness, unit:'%', descriptionText:"Picture brightness is ${pictureBrightness}%", type:type
                    utils_sendEvent name:'pictureContrast', value:pictureContrast, unit:'%', descriptionText:"Picture contrast is ${pictureContrast}%", type:type
                    utils_sendEvent name:'pictureColor', value:pictureColor, unit:'%', descriptionText:"Picture color is ${pictureColor}%", type:type
                    utils_sendEvent name:'pictureBacklight', value:pictureBacklight, unit:'%', descriptionText:"Picture backlight is ${pictureBacklight}%", type:type
                    utils_sendEvent name:'pictureMode', value:pictureMode, descriptionText:"Picture mode is ${pictureMode}", type:type
                    return

                case { contains it, [category:'sound'] }:
                    String soundOutput = payload.settings?.soundOutput
                    utils_sendEvent name:'soundOutput', value:soundOutput, descriptionText:"Sound output is ${soundOutput}", type:type

                    String soundMode = payload.settings?.soundMode
                    utils_sendEvent name:'soundMode', value:soundMode, descriptionText:"Sound mode is ${soundMode}", type:type
                    return

                // ssap://com.webos.media/getForegroundAppInfo (subscription)
                case { contains it, [foregroundAppInfo:null] }:
                    String transportStatus = utils_parseForegroundAppInfo(payload.foregroundAppInfo)
                    // The TV's own play state, before it is mapped to transportStatus. Only the state and the app
                    // ID are logged, reduced to safe characters.
                    Map window = (payload.foregroundAppInfo as List<Map>)?.find { it.windowId != '' }
                    log_debug "▶ Play state '${utils_safeToken(window?.playState)}' from app '${utils_safeToken(window?.appId)}' → transportStatus ${transportStatus}"
                    utils_sendEvent name:'transportStatus', value:transportStatus, descriptionText:"Media transport status is ${transportStatus}", type:type
                    return

                // ssap://tv/getExternalInputList (request)
                case { contains it, [devices:null] }:
                    Map<String, String> inputs = [:]
                    payload.devices.each { inputs[it.appId as String] = utils_plainText(it.label as String) }
                    state.activityInputs = inputs
                    utils_dropOldActivities()
                    runIn 5, 'updateActivities'
                    return

                // ssap://com.webos.applicationManager/listLaunchPoints (request)
                case { contains it, [launchPoints:null] }:
                    Map<String, String> apps = [:]
                    payload.launchPoints.each { apps[it.id as String] = utils_plainText(it.title as String) }
                    state.activityApps = apps
                    utils_dropOldActivities()
                    runIn 5, 'updateActivities'
                    return

                // ssap://settings/getSystemSettings (request)
                case { contains it, [category:'network'] }:
                    utils_dataValue 'networkName', payload.settings?.deviceName
                    return

                // ssap://com.webos.service.update/getCurrentSWInformation (request)
                case { contains it, [sw_type:null] }:
                    utils_dataValue 'fwVersion', "${payload.product_name} / ${payload.major_ver}.${payload.minor_ver}"
                    return

                // ssap://com.webos.service.tvpower/power/turnOnScreen (request)
                case { contains it, [state:'Screen Off'] }:
                    utils_sendEvent name:'screen', value:'off', descriptionText:'Screen is off', type:type
                    return

                case { contains it, [state:'Active'] }:
                    utils_sendEvent name:'screen', value:'on', descriptionText:'Screen is on', type:type
                    return

                case { contains it, [state:'Screen Saver'] }:
                    utils_sendEvent name:'screen', value:'screensaver', descriptionText:'Screen is in screensaver mode', type:type
                    return

                case { contains it, [state:'Active Standby'] }:
                    utils_sendEvent name:'screen', value:'standby', descriptionText:'Screen is in active standby', type:type
                    return

                // ssap://system/getSystemInfo (request)
                case { contains it, [modelName:null] }:
                    utils_dataValue 'modelName', payload.modelName
                    utils_dataValue 'receiverType', payload.receiverType

                    // Auto-start registration
                    runIn 1, 'register'
                    return

                // ssap://com.webos.service.connectionmanager/getinfo (request)
                case { contains it, [wifiInfo:null] }:
                case { contains it, [wiredInfo:null] }:
                    utils_dataValue 'wifiMacAddress', payload.wifiInfo?.macAddress
                    utils_dataValue 'wiredMacAddress', payload.wiredInfo?.macAddress
                    return

                // ssap://config/getConfigs (request)
                case { contains it, [configs:null] }:
                    utils_dataValue 'platformVersion', payload.configs['tv.nyx.platformVersion']
                    return

                // ssap://com.webos.service.networkinput/getPointerInputSocket (request)
                case { contains it, [socketPath:null] }:
                    getChildDevice("${device.deviceNetworkId}-Remote").pushButtons(payload.socketPath, "${state.remoteButtonSequence}")
                    state.remove 'remoteButtonSequence'
                    return

                // ssap://tv/executeOneShot
                case { contains it, [imageUri:null] }:
                    String image = payload.imageUri
                    utils_sendEvent name:'image', value:image, descriptionText:"Capture URL is ${image}", type:type
                    return

                // Pairing prompt (request)
                case { contains it, [pairingType:'PROMPT'] }:
                    log_warn '🙋‍♂️ Go and accept the pairing request on your TV screen. HAUL ASS!'
                    return

                // ssap://audio/getVolume (request)
                case { contains it, [soundOutput:null] }:
                    String soundOutput = payload.soundOutput ?: ''
                    utils_sendEvent name:'soundOutput', value:soundOutput, descriptionText:"Sound output is ${soundOutput}", type:type

                    if (payload.containsKey('muteStatus')) {
                        String mute = payload.muteStatus ? 'muted' : 'unmuted'
                        utils_sendEvent name:'mute', value:mute, descriptionText:"Sound is ${mute}", type:type
                    }
                    return

                // Other messages we don't care about
                case { contains it, [muteStatus:null] }:
                case { contains it, [sessionId:null] }:
                case { contains it, [volume:null] }:
                case { contains it, [toastId:null] }:
                case { contains it, [alertId:null] }:
                case { contains it, [missingConfigs:null] }:
                case { contains it, [returnValue:true, method:'setSystemSettings'] }:
                    return
            }
    }

    // Unexpected websocket message. Only its shape is logged: a raw message could contain the pairing key.
    log_error "🚩 Received unexpected websocket message: type=${msg.type ?: 'unknown'} id=${responseId ?: 'none'} payloadKeys=${msg.payload instanceof Map ? msg.payload.keySet() : []}"
}

// ===================================================================================================================
// Logging helpers (something like this should be part of the SDK and not implemented by each driver)
// ===================================================================================================================

private void log_debug(String message, String prefix = device.displayName) {
    if (logLevel == '1') log.debug "${prefix} ${message.uncapitalize()}"
}
private void log_info(String message, String prefix = device.displayName) {
    if (logLevel <= '2') log.info "${prefix} ${message.uncapitalize()}"
}
private void log_warn(String message, String prefix = device.displayName) {
    if (logLevel <= '3') log.warn "${prefix} ${message.uncapitalize()}"
}
private void log_error(String message, String prefix = device.displayName) {
    log.error "${prefix} ${message.uncapitalize()}"
}

// ===================================================================================================================
// Helper methods (keep them simple, keep them dumb)
// ===================================================================================================================

// The pairing key lives in a masked password preference, never in State Variables or the logs.
// Hubitat has no encrypted store: the key is still kept unencrypted on the hub and in hub backups.
private String utils_pairingKey() {
    String key = (settings?.clientKey ?: state.pk) as String
    return key?.trim() ? key.trim() : null
}
// Saves a key the TV just issued. The copy in state is a fallback only: it is removed once a later run reads
// the same key back from the preference, so a preference Hubitat didn't save can never cause a pairing loop.
private void utils_storePairingKey(String key) {
    if (!key?.trim()) return
    if (key.trim() == (settings?.clientKey as String)?.trim()) {
        state.remove 'pk'
        return
    }
    device.updateSetting 'clientKey', [value:key.trim(), type:'password']
    state.pk = key.trim() // security-check: allow S1 (temporary fallback until the preference is verified)
    state.remove 'pkMoveAttempts'
    log_info '🔑 Paired with the TV; saving the pairing key in the Pairing key preference'
}
// Moves a key from state (earlier versions, or a new key not yet verified) to the preference, and deletes
// the state copy only after the preference is read back with the same value in a later run.
private void utils_migratePairingKey() {
    if (!state.pk) return
    String pk = state.pk.toString().trim()
    String saved = (settings?.clientKey as String)?.trim()
    if (saved == pk) {
        state.remove 'pk'
        state.remove 'pkMoveAttempts'
        log_info '🔑 The pairing key is now kept only in the masked Pairing key preference'
        return
    }
    if (saved) return // a different key was entered in Preferences; keep both until pairing settles it
    if (((state.pkMoveAttempts ?: 0) as Integer) >= 3) return // retried again after Save Preferences
    int attempts = ((state.pkMoveAttempts ?: 0) as Integer) + 1
    state.pkMoveAttempts = attempts
    device.updateSetting 'clientKey', [value:pk, type:'password']
    if (attempts == 3) log_warn '🔑 Hubitat has not saved the Pairing key preference after 3 attempts; the key stays in State Variables so the TV keeps working'
    else if (attempts < 3) log_debug "🔑 Saving the pairing key in the Pairing key preference (attempt ${attempts})"
}

// Only a plain dotted IPv4 address: no host names, ports, paths or user info that could redirect traffic.
private static boolean utils_isIPv4(String value) {
    return value != null && value.trim() ==~ /^((25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)\.){3}(25[0-5]|2[0-4]\d|1\d\d|[1-9]?\d)$/
}

// Only http(s) links, without spaces or markup, may be sent to the TV's browser or media player.
private static boolean utils_isWebUrl(String value) {
    return value != null && value.trim() ==~ /(?i)^https?:\/\/[^\s<>"'`]+$/
}

// Removes angle brackets from text that comes from outside the hub, so it can't add markup to the hub's pages.
private static String utils_plainText(String value) {
    return value == null ? null : value.replaceAll(/[<>]/, '')
}

// Explains TV error responses that are expected in normal use, or returns null for a real error.
private static String utils_knownErrorNote(Map msg, Map requestInfo) {
    String code = msg.error?.toString() ?: ''
    if (code.startsWith('401') && requestInfo?.uri == SW_INFO_URI) return SW_INFO_NOTE
    if (code.startsWith('500') && requestInfo?.uri == CURRENT_CHANNEL_URI) return NOT_LIVE_TV_NOTE
    return null
}

private void utils_sendMessage(Map message, boolean checkState = true) {
    if (!utils_isIPv4(ipAddr)) {
        log_warn 'Device IPv4 address not set in Preferences tab. Make sure you are using DHCP reservation for the TV\'s IP Address!'
        return
    }

    if (checkState && "${device.currentValue('switch', true)}" != 'on') {
        log_info 'Device is not switched on. Command not sent.'
        return
    }

    if (checkState && "${device.currentValue('websocket', true)}" != 'online') {
        log_info 'Websocket is not connected anymore. Connecting now ...'
        runIn 1, 'connect'
        return
    }

    if (!message.containsKey('payload')) message.payload = [:]

    // Send websocket message
    state.lastTx = now()
    message.id = "hubitat_${now()}"
    message.sourceId = 'hubitat.hub'

    // Track only request metadata; never persist payloads, keys, or registration certificates.
    Map pending = state.diagnosticRequests instanceof Map ? state.diagnosticRequests : [:]
    if (pending.size() >= 60) pending.clear() // bounded diagnostics; old responses become unmatched
    pending[message.id.toString()] = [type:message.type?.toString(), uri:message.uri?.toString()]
    state.diagnosticRequests = pending
    log_debug "DIAG TX id=${message.id} type=${message.type} uri=${message.uri ?: 'none'} payloadKeys=${message.payload instanceof Map ? message.payload.keySet() : []}"
    String payload = new JsonBuilder(message)
    interfaces.webSocket.sendMessage(payload)
}
private void utils_sendEvent(Map event) {
    if (event.value == null || event.value == '') return
    // Values come from the TV (app names, channel names, ...): keep markup out of the hub's pages
    if (!(event.value instanceof Number)) event.value = utils_plainText(event.value.toString())
    if (event.descriptionText) event.descriptionText = utils_plainText(event.descriptionText.toString())
    if ("${device.currentValue(event.name, true)}" != "${event.value}") {
        log_info "${event.descriptionText} [${event.type}]"
    } else {
        log_debug "${event.descriptionText} [${event.type}]"
    }
    sendEvent event
}
private void utils_dataValue(String key, String value) {
    if (value == null || value == '') return
    value = utils_plainText(value)
    log_debug "Update data value: ${key}=${value}"
    updateDataValue key, value
}
private String utils_parseStatus(String message) {
    switch (message) {
        case 'status: open': return 'online'
        case 'status: closing': return 'offline'
        case ~/^failure: connect timed out.*/: return 'offline'
        case ~/^failure: unexpected end of stream on http:\/\/.*/:
            log_warn 'Failed to establish a stable websocket connection to your TV. You should enable SSL in the Preferences tab. DO IT!'
            return 'offline'
        case ~/^failure: .*/:
            log_info "Oh snap! ${message}"
            return 'offline'
        default: return 'offline'
    }
}
// Letters, digits, dots, hyphens and underscores only, at most 60 characters, so a TV value can't inject into the log.
private static String utils_safeToken(Object value) {
    String s = "${value ?: ''}".replaceAll(/[^A-Za-z0-9._-]/, '')
    return s ? s.take(60) : 'none'
}
// 'loaded' means the media is loaded but not playing: at a normal start it lasts a moment before 'playing', and an
// app that reloads its media and stays in 'loaded' is paused on screen (Plex, hub test 2026-12-31).
private String utils_parseForegroundAppInfo(List<Map> foregroundAppInfo) {
    String playState = foregroundAppInfo.find { it.windowId != '' }?.playState
    if (playState == 'playing') return 'playing'
    return playState in ['paused', 'loaded'] ? 'paused' : 'stopped'
}
private void util_wakeOnLan(String macAddr) {
    if (macAddr == null || macAddr == '') return
    String cmd = "wake on lan ${macAddr.replaceAll(':', '').toUpperCase()}"
    log_debug "◀ Sending LAN command: ${cmd}"
    sendHubCommand(new HubAction(cmd, Protocol.LAN))
}
// All known activities as app ID → label: the built-in ones, then the TV's apps, then its inputs.
// Until both of the TV's lists have arrived, a table saved by 2.0.0 or earlier fills the gaps.
private Map<String, String> utils_activities() {
    Map<String, String> all = [:]
    all.putAll(BUILT_IN_ACTIVITIES)
    if ((state.activityApps == null || state.activityInputs == null) && state.activities instanceof Map) all.putAll(state.activities as Map)
    if (state.activityApps instanceof Map) all.putAll(state.activityApps as Map)
    if (state.activityInputs instanceof Map) all.putAll(state.activityInputs as Map)
    return all
}

// The old single table is removed once both of the TV's lists are kept separately.
private void utils_dropOldActivities() {
    if (state.activityApps != null && state.activityInputs != null) state.remove 'activities'
}

// The TV app ID for an activity: found by its label in the TV's lists; otherwise 'HDMI n' maps to the TV's standard
// input ID com.webos.app.hdmin, and a name that already is an app ID (such as com.webos.app.hdmi4) is used as it is.
// Returns null for anything else, so a label is never sent to the TV as an app ID.
private String utils_activityAppId(String name) {
    if (name == null || name.trim() == '') return null
    String wanted = name.trim()
    Map<String, String> known = utils_activities()
    String appId = known.find { it.value == wanted }?.key
    if (appId) return appId
    if (wanted ==~ /(?i)HDMI\s*\d{1,2}/) return 'com.webos.app.hdmi' + wanted.replaceAll(/\D/, '')
    if (known.containsKey(wanted) || wanted ==~ /[A-Za-z0-9_-]+(\.[A-Za-z0-9_-]+)+/) return wanted
    return null
}

void updateActivities() {
    List<String> activities = utils_activities().values().toList().unique().sort()
    utils_sendEvent name:'activities', value:new JsonBuilder(activities), descriptionText:"Supported activities is ${activities}", type:type
}

// switch/case syntactic sugar
@CompileStatic private boolean contains(Map msg, Map spec) {
    return msg.keySet().containsAll(spec.keySet()) && spec.every { it.value == null || it.value == msg[it.key] }
}
