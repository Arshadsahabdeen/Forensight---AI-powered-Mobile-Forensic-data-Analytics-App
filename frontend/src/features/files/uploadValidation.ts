import { formatBytes } from '../../lib/format';

export const ACCEPTED_EXTENSIONS = ['.xml', '.ufdr', '.zip'];
export const MAX_UPLOAD_BYTES = 100 * 1024 * 1024;

/** Client-side pre-check; the server re-validates extension, content signature and size. */
export function validateUpload(file: File | null): string | null {
  if (!file) return 'Choose a file to upload.';
  const lower = file.name.toLowerCase();
  if (!ACCEPTED_EXTENSIONS.some((ext) => lower.endsWith(ext))) return 'Only .xml, .ufdr and .zip extraction files are supported.';
  if (file.size === 0) return 'The selected file is empty.';
  if (file.size > MAX_UPLOAD_BYTES) return `The file is ${formatBytes(file.size)}; the maximum is ${formatBytes(MAX_UPLOAD_BYTES)}.`;
  return null;
}
