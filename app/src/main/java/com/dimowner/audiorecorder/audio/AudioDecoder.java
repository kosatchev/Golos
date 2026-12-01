/*
 * Copyright 2020 Dmytro Ponomarenko
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.dimowner.audiorecorder.audio;

import android.content.Context;
import android.net.Uri;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.AudioFormat;

import com.dimowner.audiorecorder.ARApplication;
import com.dimowner.audiorecorder.AppConstants;
import com.dimowner.audiorecorder.IntArrayList;
import com.dimowner.audiorecorder.v2.audio.AudioFileMetadata;
import com.dimowner.audiorecorder.util.FileUtil;

import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

import androidx.annotation.NonNull;
import timber.log.Timber;

import static com.dimowner.audiorecorder.AppConstants.SUPPORTED_EXT;

/**
 * Created on 14.03.2020.
 * @author Dimowner
 */
public class AudioDecoder {
	private static final int QUEUE_INPUT_BUFFER_EFFECTIVE = 1; // Most effective and fastest
	private static final int QUEUE_INPUT_BUFFER_SIMPLE = 2;	// Less effective and slower

	private float dpPerSec = AppConstants.SHORT_RECORD_DP_PER_SECOND;

	private int sampleRate;
	private int channelCount;
	private int pcmEncoding = AudioFormat.ENCODING_PCM_16BIT;
	private int pcmSampleBytes = 2;
	private int[] oneFrameAmps;
	private int frameIndex = 0;

	private Context documentContext;
	private Uri documentUri;
	private long documentSize;
	private long duration;

	private IntArrayList gains;

	private AudioDecoder() {
	}

	public static void decode(@NonNull String fileName, @NonNull AudioDecodingListener decodeListener) {
		try {
			File file = new File(fileName);
			if (!file.exists()) {
				throw new java.io.FileNotFoundException(fileName);
			}
			String name = file.getName().toLowerCase(java.util.Locale.ROOT);
			String[] components = name.split("\\.");
			if (components.length < 2) {
				throw new IOException();
			}
			if (!Arrays.asList(SUPPORTED_EXT).contains(components[components.length - 1])) {
				throw new IOException();
			}
			AudioDecoder decoder = new AudioDecoder();
			decoder.decodeFile(file, decodeListener, QUEUE_INPUT_BUFFER_EFFECTIVE);
		} catch (Exception e) {
			decodeListener.onError(e);
		}
	}

	public static void decode(Context context, String path, AudioDecodingListener listener) {
		if (!path.startsWith("content://")) { decode(path, listener); return; }
		try {
			AudioDecoder decoder = new AudioDecoder();
			decoder.documentContext = context.getApplicationContext();
			decoder.documentUri = Uri.parse(path);
			try (android.database.Cursor cursor = context.getContentResolver().query(decoder.documentUri,
					new String[]{android.provider.OpenableColumns.SIZE}, null, null, null)) {
				if (cursor != null && cursor.moveToFirst()) decoder.documentSize = cursor.getLong(0);
			}
			decoder.decodeFile(new File("document.wav"), listener, QUEUE_INPUT_BUFFER_EFFECTIVE);
		} catch (Exception error) { listener.onError(error); }
	}

	private int calculateSamplesPerFrame() {
		return (int)(sampleRate / dpPerSec);
	}

	private int frameGain(int count) {
		int peak = 0;
		for (int i = 0; i < count; i++) peak = Math.max(peak, Math.abs(oneFrameAmps[i]));
		return (int) Math.sqrt(peak);
	}

	private static int pcmSampleBytes(int encoding) {
		switch (encoding) {
			case AudioFormat.ENCODING_PCM_8BIT: return 1;
			case AudioFormat.ENCODING_PCM_16BIT: return 2;
			case AudioFormat.ENCODING_PCM_24BIT_PACKED: return 3;
			case AudioFormat.ENCODING_PCM_32BIT:
			case AudioFormat.ENCODING_PCM_FLOAT: return 4;
			default: throw new IllegalArgumentException("Unsupported decoder PCM encoding: " + encoding);
		}
	}

	/** Normalize all codec output to the same PCM16 amplitude scale before downsampling. */
	private int readPcmSample(ByteBuffer buffer) {
		switch (pcmEncoding) {
			case AudioFormat.ENCODING_PCM_8BIT: return ((buffer.get() & 255) - 128) * 256;
			case AudioFormat.ENCODING_PCM_24BIT_PACKED:
				return ((buffer.get() & 255) | ((buffer.get() & 255) << 8) | (buffer.get() << 16)) >> 8;
			case AudioFormat.ENCODING_PCM_32BIT: return buffer.getInt() >> 16;
			case AudioFormat.ENCODING_PCM_FLOAT:
				float value = buffer.getFloat();
				return Float.isFinite(value) ? Math.round(Math.max(-1f, Math.min(1f, value)) * 32768f) : 0;
			default: return buffer.getShort();
		}
	}

	private void outputFormat(MediaFormat format) {
		int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
		int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
		if (rate <= 0 || channels <= 0) throw new IllegalArgumentException("Invalid decoder PCM format");
		int encoding = format.containsKey(MediaFormat.KEY_PCM_ENCODING)
				? format.getInteger(MediaFormat.KEY_PCM_ENCODING) : AudioFormat.ENCODING_PCM_16BIT;
		int width = pcmSampleBytes(encoding);
		if (rate != sampleRate || channels != channelCount) {
			if (frameIndex > 0) gains.add(frameGain(frameIndex));
			frameIndex = 0;
			sampleRate = rate;
			channelCount = channels;
			oneFrameAmps = new int[Math.multiplyExact(Math.max(1, calculateSamplesPerFrame()), channels)];
		}
		pcmEncoding = encoding;
		pcmSampleBytes = width;
	}

	/** One attempt owns its codec/extractor, including setup failures and late callbacks. */
	private static final class DecodeResources {
		final MediaExtractor extractor = new MediaExtractor();
		final AtomicBoolean closed = new AtomicBoolean();
		MediaCodec codec;

		boolean close() {
			if (!closed.compareAndSet(false, true)) return false;
			if (codec != null) {
				try { codec.stop(); } catch (RuntimeException error) { Timber.w(error); }
				try { codec.release(); } catch (RuntimeException error) { Timber.w(error); }
			}
			try { extractor.release(); } catch (RuntimeException error) { Timber.w(error); }
			return true;
		}
	}

	private void decodeFile(@NonNull final File mInputFile, @NonNull final AudioDecodingListener decodeListener, final int queueType)
			throws IOException, OutOfMemoryError, IllegalStateException {
		DecodeResources resources = new DecodeResources();
		try {
			startDecode(mInputFile, decodeListener, queueType, resources);
		} catch (IOException | RuntimeException | Error failure) {
			resources.close();
			throw failure;
		}
	}

	private void startDecode(@NonNull final File mInputFile, @NonNull final AudioDecodingListener decodeListener,
			final int queueType, final DecodeResources resources) throws IOException {
		gains = new IntArrayList();
		final MediaExtractor extractor = resources.extractor;
		MediaFormat format = null;
		int i;

		if (documentUri != null) extractor.setDataSource(documentContext, documentUri, null);
		else extractor.setDataSource(mInputFile.getPath());
		int numTracks = extractor.getTrackCount();
		// find and select the first audio track present in the file.
		for (i = 0; i < numTracks; i++) {
			format = extractor.getTrackFormat(i);
			try {
				if (format.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
					extractor.selectTrack(i);
					break;
				}
			} catch (Exception e) {
				Timber.e(e);
			}
		}

		if (i == numTracks || format == null) {
			throw new IOException("No audio track found in " + mInputFile.toString());
		}
		try {
			channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
		} catch (Exception e) {
			throw new IOException("Could not read channel count from " + mInputFile.getName(), e);
		}
		try {
			sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
		} catch (Exception e) {
			throw new IOException("Could not read sample rate from " + mInputFile.getName(), e);
		}
		try {
			if (format.containsKey(MediaFormat.KEY_DURATION)) {
				duration = format.getLong(MediaFormat.KEY_DURATION);
			}
		} catch (Exception e) {
			Timber.e(e);
		}

		//TODO: Make waveform independent from dpPerSec!!!
		dpPerSec = ARApplication.getDpPerSecond((float) duration/1000000f);
		if (sampleRate <= 0 || channelCount <= 0) throw new IOException("Invalid audio sample rate or channels");
		oneFrameAmps = new int[Math.multiplyExact(Math.max(1, calculateSamplesPerFrame()), channelCount)];
		outputFormat(format);

		String mimeType;
		try {
			mimeType = format.getString(MediaFormat.KEY_MIME);
		} catch (Exception e) {
			throw new IOException("Could not read MIME type from " + mInputFile.getName(), e);
		}
		if (mimeType == null || mimeType.isEmpty()) {
			throw new IOException("Empty MIME type for " + mInputFile.getName());
		}
		//Start decoding
		MediaCodec decoder = MediaCodec.createDecoderByType(mimeType);
		resources.codec = decoder;

		decodeListener.onStartProcessing(duration, channelCount, sampleRate);
		decoder.setCallback(new MediaCodec.Callback() {

			private boolean mOutputEOS = false;
			private boolean mInputEOS = false;
			private long decoded = 0;
			private long totalSize = documentUri == null ? mInputFile.length() : documentSize;
			private int percent = 0;

			private void fail(Exception exception, boolean retry) {
				if (!resources.close()) return;
				Timber.e(exception);
				if (decodeListener.isCanceled()) {
					decodeListener.onProcessingCancel();
				} else if (retry && queueType == QUEUE_INPUT_BUFFER_EFFECTIVE) {
					try {
						AudioDecoder decoder = new AudioDecoder();
						decoder.documentContext = documentContext;
						decoder.documentUri = documentUri;
						decoder.documentSize = documentSize;
						decoder.decodeFile(mInputFile, decodeListener, QUEUE_INPUT_BUFFER_SIMPLE);
					} catch (RuntimeException | IOException | OutOfMemoryError e) {
						decodeListener.onError(exception);
					}
				} else {
					decodeListener.onError(exception);
				}
			}

			@Override
			public void onError(@NonNull MediaCodec codec, @NonNull MediaCodec.CodecException exception) {
				fail(exception, true);
			}

			@Override
			public void onOutputFormatChanged(@NonNull MediaCodec codec, @NonNull MediaFormat format) {
				if (resources.closed.get()) return;
				try { outputFormat(format); } catch (RuntimeException error) { fail(error, false); }
			}

			@Override
			public void onInputBufferAvailable(@NonNull MediaCodec codec, int index) {
				if (resources.closed.get() || mOutputEOS || mInputEOS) return;
				try {
					if (decodeListener.isCanceled()) {
						if (resources.close()) decodeListener.onProcessingCancel();
						return;
					}
					ByteBuffer inputBuffer = codec.getInputBuffer(index);
					if (inputBuffer == null) throw new IllegalStateException("Missing decoder input buffer");
					long sampleTime = 0;
					int result;
					if (queueType == QUEUE_INPUT_BUFFER_EFFECTIVE) {
						int total = 0;
						boolean advanced = false;
						int maxresult = 0;
						do {
							result = extractor.readSampleData(inputBuffer, total);
							if (result >= 0) {
								total += result;
								sampleTime = extractor.getSampleTime();
								advanced = extractor.advance();
								maxresult = Math.max(maxresult, result);
							}
						} while (result >= 0 && total < maxresult * 5 && advanced && inputBuffer.capacity() - inputBuffer.limit() > maxresult*3);//3 it is just for insurance. When remove it crash happens. it is ok if replace it by 2 number.
						decoded += total;
						if (total > 0) {
							if (advanced) {
								codec.queueInputBuffer(index, 0, total, sampleTime, 0);
							} else {
								// Last chunk: queue the data together with the EOS flag so it
								// is not discarded. Without this, short files (e.g. <2 s WAV
								// at 8 kHz) where all audio fits in a single read result in an
								// empty gains array and a blank waveform.
								codec.queueInputBuffer(index, 0, total, sampleTime, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
								mInputEOS = true;
							}
						} else {
							codec.queueInputBuffer(index, 0, 0, -1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
							mInputEOS = true;
						}
					} else {
						//If QUEUE_INPUT_BUFFER_EFFECTIVE failed then trying this way.
						result = extractor.readSampleData(inputBuffer, 0);
						decoded += result;
						if (result >= 0) {
							sampleTime = extractor.getSampleTime();
							codec.queueInputBuffer(index, 0, result, sampleTime, 0);
							extractor.advance();
						} else {
							codec.queueInputBuffer(index, 0, 0, -1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
							mInputEOS = true;
						}
					}
				} catch (RuntimeException e) {
					fail(e, false);
					return;
				}
				int curProgress = totalSize > 0 ? Math.min(100, (int)(100*decoded/(float)totalSize)) : 0;
				if (curProgress != percent) {
					percent = curProgress;
					decodeListener.onProcessingProgress(percent);
				}
			}

			@Override
			public void onOutputBufferAvailable(@NonNull MediaCodec codec, int index, @NonNull MediaCodec.BufferInfo info) {
				if (resources.closed.get()) return;
				try {
					ByteBuffer outputBuffer = codec.getOutputBuffer(index);
					if (info.size > 0) {
						if (outputBuffer == null) throw new IllegalStateException("Missing decoder output buffer");
						outputBuffer.limit(info.offset + info.size);
						outputBuffer.position(info.offset);
						outputBuffer.order(ByteOrder.LITTLE_ENDIAN);
						if (outputBuffer.remaining() % pcmSampleBytes != 0)
							throw new IllegalArgumentException("Incomplete decoder PCM sample");
						while (outputBuffer.remaining() > 0) {
							oneFrameAmps[frameIndex] = readPcmSample(outputBuffer);
							frameIndex++;
							if (frameIndex >= oneFrameAmps.length) {
								gains.add(frameGain(oneFrameAmps.length));
								frameIndex = 0;
							}
						}
					}

					mOutputEOS |= ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0);
					codec.releaseOutputBuffer(index, false);

					if (mOutputEOS) {
						// Emit the final partial frame (if any samples accumulated but
						// did not yet fill a complete frame). Without this, recordings
						// whose total sample count is not a multiple of the frame size
						// silently drop the trailing samples; for very short files this
						// can mean ALL samples are lost.
						if (frameIndex > 0) {
							gains.add(frameGain(frameIndex));
							frameIndex = 0;
						}
						if (!resources.close()) return;
						if (decodeListener.isCanceled()) {
							decodeListener.onProcessingCancel();
						} else {
							decodeListener.onProcessingProgress(100);
							decodeListener.onFinishProcessing(gains.getData(), duration);
						}
					}
				} catch (RuntimeException e) {
					fail(e, false);
				}
			}
		});
		decoder.configure(format, null, null, 0);
		decoder.start();
	}

	public static AudioFileMetadata readRecordInfo(@NonNull final File inputFile)
			throws OutOfMemoryError, IllegalStateException {

		MediaExtractor extractor = null;
		try {
			if (!inputFile.exists()) {
				throw new java.io.FileNotFoundException(inputFile.getAbsolutePath());
			}
			String name = inputFile.getName().toLowerCase(java.util.Locale.ROOT);
			String[] components = name.split("\\.");
			if (components.length < 2) {
				throw new IOException();
			}
			if (!FileUtil.isSupportedExtension(components[components.length - 1])) {
				throw new IOException();
			}

			extractor = new MediaExtractor();
			MediaFormat format = null;
			int i;

			extractor.setDataSource(inputFile.getPath());
			int numTracks = extractor.getTrackCount();
			// find and select the first audio track present in the file.
			for (i = 0; i < numTracks; i++) {
				format = extractor.getTrackFormat(i);
				try {
					if (format.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
						extractor.selectTrack(i);
						break;
					}
				} catch (Exception e) {
					Timber.e(e);
				}
			}

			if (i == numTracks || format == null) {
				throw new IOException("No audio track found in " + inputFile.toString());
			}
			int channelCount;
			try {
				if (format.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) {
					channelCount = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
				} else {
					channelCount = 0;
				}
			} catch (Exception e) {
				Timber.e(e);
				channelCount = 0;
			}
			int sampleRate;
			try {
				if (format.containsKey(MediaFormat.KEY_SAMPLE_RATE)) {
					sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
				} else {
					sampleRate = 0;
				}
			} catch (Exception e) {
				Timber.e(e);
				sampleRate = 0;
			}

			long duration;
			try {
				if (format.containsKey(MediaFormat.KEY_DURATION)) {
					duration = format.getLong(MediaFormat.KEY_DURATION);
				} else {
					duration = 0;
				}
			} catch (Exception e) {
				Timber.e(e);
				duration = 0;
			}

			int bitrate;
			try {
				if (format.containsKey(MediaFormat.KEY_BIT_RATE)) {
					bitrate = format.getInteger(MediaFormat.KEY_BIT_RATE);
				} else if (duration > 0) {
					int estimated = (int) (inputFile.length() * 8000000L / duration);
					bitrate = snapToStandardBitrate(estimated);
				} else {
					bitrate = 0;
				}
			} catch (Exception e) {
				Timber.e(e);
				bitrate = 0;
			}

			String mimeType;
			try {
				mimeType= format.getString(MediaFormat.KEY_MIME);
			} catch (Exception e) {
				Timber.e(e);
				mimeType = "";
			}

			return new AudioFileMetadata(
					FileUtil.removeFileExtension(inputFile.getName()),
					readFileFormat(inputFile, mimeType),
					duration,
					inputFile.length(),
					inputFile.getAbsolutePath(),
					inputFile.lastModified(),
					sampleRate,
					channelCount,
					bitrate
			);
		} catch (Exception e) {
			Timber.e(e);
			return new AudioFileMetadata(
					FileUtil.removeFileExtension(inputFile.getName()), "", 0, inputFile.length(),
					inputFile.getAbsolutePath(), inputFile.lastModified(), 0, 0, 0
			);
		} finally {
			if (extractor != null) extractor.release();
		}
	}

	public static String readRecordMime(@NonNull final File inputFile) {
		MediaExtractor extractor = null;
		try {
			if (!inputFile.exists()) {
				throw new java.io.FileNotFoundException(inputFile.getAbsolutePath());
			}
			String name = inputFile.getName().toLowerCase(java.util.Locale.ROOT);
			String[] components = name.split("\\.");
			if (components.length < 2) {
				throw new IOException();
			}

			extractor = new MediaExtractor();
			MediaFormat format = null;
			int i;

			extractor.setDataSource(inputFile.getPath());
			int numTracks = extractor.getTrackCount();
			// find and select the first audio track present in the file.
			for (i = 0; i < numTracks; i++) {
				format = extractor.getTrackFormat(i);
				try {
					if (format.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
						extractor.selectTrack(i);
						break;
					}
				} catch (Exception e) {
					Timber.e(e);
				}
			}

			if (i == numTracks || format == null) {
				throw new IOException("No audio track found in " + inputFile.toString());
			}

			String mimeType;
			try {
				if (format.containsKey(MediaFormat.KEY_MIME)) {
					mimeType = format.getString(MediaFormat.KEY_MIME);
				} else {
					mimeType = "";
				}
			} catch (Exception e) {
				Timber.e(e);
				mimeType = "";
			}
			return mimeType;
		} catch (Exception e) {
			Timber.e(e);
		} finally {
			if (extractor != null) extractor.release();
		}
		return "audio/*";
	}

	private static int snapToStandardBitrate(int estimatedBitrate) {
		int[] standardBitrates = {12000, 24000, 48000, 96000, 128000, 192000, 256000, 288000};
		int closest = standardBitrates[0];
		int minDiff = Math.abs(estimatedBitrate - closest);
		for (int standard : standardBitrates) {
			int diff = Math.abs(estimatedBitrate - standard);
			if (diff < minDiff) {
				minDiff = diff;
				closest = standard;
			}
		}
		// If the estimated logic is off by more than 20% from the closest standard, keep the estimate just in case
		if (minDiff > closest * 0.2f) {
			return estimatedBitrate;
		}
		return closest;
	}

	private static String readFileFormat(File file, String mime) {
		String name = file.getName().toLowerCase(java.util.Locale.ROOT);
		if (name.contains(AppConstants.FORMAT_M4A) || (mime != null && mime.contains("audio") && mime.contains("mp4a"))) {
			return AppConstants.FORMAT_M4A;
		} else if (name.contains(AppConstants.FORMAT_WAV) || (mime != null && mime.contains("audio") && mime.contains("raw"))) {
			return AppConstants.FORMAT_WAV;
		} else if (name.contains(AppConstants.FORMAT_3GP) || (mime != null && mime.contains("audio") && mime.contains("3gpp"))) {
			return AppConstants.FORMAT_3GP;
		} else if (name.contains(AppConstants.FORMAT_3GPP)) {
			return AppConstants.FORMAT_3GPP;
		} else if (name.contains(AppConstants.FORMAT_MP3) || (mime != null && mime.contains("audio") && mime.contains("mpeg"))) {
			return AppConstants.FORMAT_MP3;
		} else if (name.contains(AppConstants.FORMAT_AMR)) {
			return AppConstants.FORMAT_AMR;
		} else if (name.contains(AppConstants.FORMAT_AAC)) {
			return AppConstants.FORMAT_AAC;
		} else if (name.contains(AppConstants.FORMAT_MP4)) {
			return AppConstants.FORMAT_MP4;
		} else if (name.contains(AppConstants.FORMAT_OGG)) {
			return AppConstants.FORMAT_OGG;
		} else if (name.contains(AppConstants.FORMAT_FLAC) || (mime != null && mime.contains("audio") && mime.contains(AppConstants.FORMAT_FLAC))) {
			return AppConstants.FORMAT_FLAC;
		}
		return "";

	}
}
