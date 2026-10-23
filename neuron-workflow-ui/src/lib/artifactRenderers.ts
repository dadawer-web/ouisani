import type { ArtifactRecord } from "@/lib/approvalEvidence";

export interface ArtifactRenderModel {
  readonly kind: "metadata" | "patch";
  readonly title: string;
  readonly fields: readonly { readonly label: string; readonly value: string }[];
}

function safe(value: string | null | undefined): string {
  return value && value.trim() ? value : "未知";
}

/** Metadata-only renderer. It never fetches artifact contents or renders secrets. */
export function renderArtifactMetadata(artifact: ArtifactRecord): ArtifactRenderModel {
  const isPatch = artifact.mediaType === "text/x-diff" || artifact.mediaType === "application/vnd.patch";
  return {
    kind: isPatch ? "patch" : "metadata",
    title: isPatch ? "Patch 元数据" : "Artifact 元数据",
    fields: [
      { label: "Artifact", value: artifact.artifactId },
      { label: "类型", value: safe(artifact.mediaType) },
      { label: "Schema", value: safe(artifact.schemaVersion) },
      { label: "位置引用", value: safe(artifact.locationRef) },
      { label: "Digest", value: safe(artifact.contentDigest) },
      { label: "大小", value: `${artifact.size} bytes` },
      { label: "验证", value: `${safe(artifact.status)} · ${safe(artifact.verificationCode)}` },
    ],
  };
}
