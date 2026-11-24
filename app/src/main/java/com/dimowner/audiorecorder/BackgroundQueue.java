package com.dimowner.audiorecorder;

import android.os.Handler;
import android.os.Looper;
import android.os.Message;

import java.util.concurrent.CountDownLatch;
import java.lang.ref.WeakReference;

import timber.log.Timber;

public class BackgroundQueue extends Thread {

	private volatile Handler handler = null;
	private final CountDownLatch countDownLatch = new CountDownLatch(1);

	public BackgroundQueue(final String threadName) {
		setName(threadName);
		start();
	}

	public void postRunnable(Runnable runnable) {
		postRunnable(runnable, 0);
	}

	public void postRunnable(Runnable runnable, long delay) {
		try {
			countDownLatch.await();
			if (delay <= 0) {
				handler.post(runnable);
			} else {
				handler.postDelayed(runnable, delay);
			}
		} catch (Exception e) {
			Timber.e(e);
		}
	}

	public void cancelRunnable(Runnable runnable) {
		try {
			countDownLatch.await();
			handler.removeCallbacks(runnable);
		} catch (Exception e) {
			Timber.e(e);
		}
	}

	public void cleanupQueue() {
		try {
			countDownLatch.await();
			handler.removeCallbacksAndMessages(null);
		} catch (Exception e) {
			Timber.e(e);
		}
	}

	public void handleMessage(Message inputMessage) {
	}

	public void close() {
        try {
            countDownLatch.await();
            handler.getLooper().quit();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            Timber.w(interrupted, "Interrupted while closing background queue");
        }
	}

	@Override
	public void run() {
		Looper.prepare();
		handler = new QueueHandler(Looper.myLooper(), this);
		countDownLatch.countDown();
		Looper.loop();
	}
    private static final class QueueHandler extends Handler {
        private final WeakReference<BackgroundQueue> owner;
        QueueHandler(Looper looper, BackgroundQueue queue) {
            super(looper);
            owner = new WeakReference<>(queue);
        }
        @Override public void handleMessage(Message message) {
            BackgroundQueue queue = owner.get();
            if (queue != null) queue.handleMessage(message);
        }
    }

}
