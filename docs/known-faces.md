# On-device known faces

Known faces is an opt-in recognition aid for the Blind profile. Open **Settings → Known faces**, enter the name to announce, and confirm that the person agrees to be enrolled. Capture two clear camera samples. Ask the person to face the camera in good light, then shift slightly before the second sample.

With the camera open, V-Sense announces a known person after matching consecutive frames. It stays quiet for unknown faces, waits while the assistant is speaking or handling an SOS, and announces the same person again after they leave and return. Use **Announce known faces automatically** in **Known faces** to switch off automatic announcements. You can still say **“Hey Rubix,”** followed by **“Who is in front of me?”**, or tap **Recognize a face**. To remove a person, open **Known faces** and choose **Remove** next to their name.

## Implementation

1. Bundled ML Kit detects a single face and its landmarks in a recent camera frame. The app aligns the eyes, nose, and mouth to a 112 × 112 crop. The detector and embedder run on fresh frames during automatic recognition with the camera visible, or on demand during manual recognition and enrollment.
2. The pretrained [MobileFaceNet model](https://huggingface.co/qualcomm/MobileFaceNet) runs with the app’s existing TensorFlow Lite runtime. It returns a normalized 128-value template. A small roster and two examples per person let the app compare templates without training a new classifier whenever someone is added.
3. The phone compares the templates by cosine similarity. The second supporting sample must meet the match threshold, and the best person must lead the runner-up by a margin. The initial threshold and margin are pilot settings that need validation on representative devices, people, and lighting.
4. Names and templates use profile-scoped encrypted Android storage. Enrollment frames stay in memory and are excluded from scene requests and SOS media. The app uses no Hub, radio, or cloud endpoint for matching.

## Test cases

Enroll two consenting people. Test each in a new camera view, then test with a consenting person who has no saved entry. Repeat with dim light, a face turned away, two people in view, and no face in view. Try the same tests without internet. Remove one person and verify that their face is no longer matched. Record missed matches and false matches separately on each phone. A photograph can match an enrolled face, so use this as a recognition aid and keep it out of authentication or access control.
