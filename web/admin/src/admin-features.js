// Older Go servers have the same API marker but do not implement these routes
// or their current semantics. Only an explicit boolean enables each feature.
export function adminFeatures(identity) {
  const legacyGo = identity?.adminApi === "go-v1";
  const capabilities = identity?.adminCapabilities;
  const supported = name => !legacyGo || (
    capabilities !== null && typeof capabilities === "object" &&
    !Array.isArray(capabilities) && Object.hasOwn(capabilities, name) && capabilities[name] === true
  );
  return {
    clientUpdates: supported("clientUpdates"),
    recycleBin: supported("recycleBin"),
    driveSettings: supported("driveSettings"),
    driveQr: supported("driveSettings") && supported("driveQr"),
    sharedMetadata: supported("sharedMetadata"),
    adminWebOnly: supported("adminWebOnly"),
  };
}
