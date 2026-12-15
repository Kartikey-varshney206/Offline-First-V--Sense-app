# Third-party notices

## Ultralytics YOLOv8n

The Android detector and the optional Hub detector ship the same YOLOv8n Float32 TFLite export. The embedded metadata identifies Ultralytics as the author, the COCO-trained YOLOv8n model, exporter version `8.4.54`, and the AGPL-3.0 license. The license text is included in [LICENSE](LICENSE). The file’s SHA-256 is recorded in the [import manifest](docs/evidence/prototype-import.sha256).

For the original weights and model source, see [Ultralytics YOLOv8](https://docs.ultralytics.com/models/yolov8/) and the [Ultralytics exporter repository](https://github.com/ultralytics/ultralytics). The metadata records a 640×640 input, batch size 1, and no half precision, INT8 quantization, or integrated NMS. To export a compatible model using the recorded exporter version:

```sh
python -m pip install ultralytics==8.4.54
yolo export model=yolov8n.pt format=tflite imgsz=640 batch=1 half=False int8=False nms=False
```

An independently exported file can differ from the bundled file because model metadata includes export-time values.

## Speech runtime and models

The Android bundle includes Sherpa-ONNX and its English GigaSpeech keyword models under Apache-2.0, plus ONNX Runtime and Silero VAD under MIT. See the [wake notices and license files](android/app/src/main/assets/third-party/), [model manifest](android/app/src/main/assets/wake/manifest.json), and [Sherpa-ONNX source](https://github.com/k2-fsa/sherpa-onnx).

Gradle, npm, and Python dependencies retain their upstream licenses. The dependency manifests and lockfiles accompany the source releases. The built-in Guardian map uses OpenStreetMap with attribution in its map view.

## MobileFaceNet

The Android face matcher includes Qualcomm AI Hub’s [MobileFaceNet Float32 TFLite export](https://huggingface.co/qualcomm/MobileFaceNet), release `v0.68.0`, using the [FoamLiu MobileFaceNet weights](https://github.com/foamliu/MobileFaceNet). The [Apache 2.0 model license](android/app/src/main/assets/third-party/mobilefacenet-LICENSE.txt) ships in the APK. The `face_recognizer.tflite` file is distributed unchanged as `faces/mobilefacenet.tflite`, SHA-256 `739531feb8a527658d8719bc2b2f058f6629f650fe47e4c5200a8260942be6e0`. Face detection uses the bundled Google ML Kit Android dependency.
