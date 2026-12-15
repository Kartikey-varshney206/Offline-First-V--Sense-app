# On-device known faces

Known faces is an opt-in recognition aid for the Blind profile. Open **Settings → Known faces**, enter the name to announce, and confirm that the person agrees to be enrolled. Capture two clear camera samples. Ask the person to face the camera in good light, then shift slightly before the second sample.

From the camera, say **“Hey Rubix,”** then **“Who is in front of me?”**, or tap **Recognize a face**. V-Sense speaks a likely match, reports that it cannot confidently match the face, or asks you to aim at one person. To remove a person, open **Known faces** and choose **Remove** next to their name.

## Implementation

1. Bundled ML Kit detects a single face and its landmarks in a recent camera frame. The app aligns the eyes, nose, and mouth to a 112 × 112 crop. The detector and embedder run only when someone requests recognition or captures an enrollment sample.
2. The pretrained [MobileFaceNet model](https://huggingface.co/qualcomm/MobileFaceNet) runs with the app’s existing TensorFlow Lite runtime. It returns a normalized 128-value template. A small roster and two examples per person let the app compare templates without training a new classifier whenever someone is added.
3. The phone compares the templates by cosine similarity. The second supporting sample must meet the match threshold, and the best person must lead the runner-up by a margin. The initial threshold and margin are pilot settings that need validation on representative devices, people, and lighting.
4. Names and templates use profile-scoped encrypted Android storage. Enrollment frames stay in memory and are excluded from scene requests and SOS media. The app uses no Hub, radio, or cloud endpoint for matching.

## Test cases

Enroll two consenting people. Test each in a new camera view, then test with a consenting person who has no saved entry. Repeat with dim light, a face turned away, two people in view, and no face in view. Try the same tests without internet. Remove one person and verify that their face is no longer matched. Record missed matches and false matches separately on each phone. A photograph can match an enrolled face, so use this as a recognition aid and keep it out of authentication or access control.
