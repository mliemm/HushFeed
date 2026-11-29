# The verification probe's one profile: what it instruments, its own package and its log tag.
function Get-VerificationProbeProfile {
    return [pscustomobject]@{ Name = 'tiktok-whole-app-v1'; Package = 'com.ss.android.ugc.trill'; ProbePackage = 'app.hushfeed.verification'
        Instrumentation = 'app.hushfeed.verification.Probe'; LogTag = 'HushfeedProbe' }
}
