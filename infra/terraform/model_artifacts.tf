import {
  to = aws_iam_user.model_artifacts_publisher
  id = "${var.project}-model-artifacts-publisher"
}

import {
  to = aws_iam_user_policy.model_artifacts_publisher
  id = "${var.project}-model-artifacts-publisher:${var.project}-model-artifacts-publisher"
}

import {
  to = aws_iam_user.model_artifacts_reader
  id = "${var.project}-model-artifacts-reader"
}

import {
  to = aws_iam_user_policy.model_artifacts_reader
  id = "${var.project}-model-artifacts-reader:${var.project}-model-artifacts-reader"
}

resource "aws_iam_user" "model_artifacts_publisher" {
  name = "${var.project}-model-artifacts-publisher"

  tags = {
    Name    = "${var.project}-model-artifacts-publisher"
    Project = var.project
  }
}

resource "aws_iam_user_policy" "model_artifacts_publisher" {
  name = "${var.project}-model-artifacts-publisher"
  user = aws_iam_user.model_artifacts_publisher.name

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ModelArtifactObjects"
        Effect   = "Allow"
        Action   = ["s3:PutObject", "s3:GetObject"]
        Resource = "${aws_s3_bucket.media.arn}/model-artifacts/*"
      },
      {
        Sid       = "ListModelArtifacts"
        Effect    = "Allow"
        Action    = "s3:ListBucket"
        Resource  = aws_s3_bucket.media.arn
        Condition = { StringLike = { "s3:prefix" = ["model-artifacts/*"] } }
      }
    ]
  })
}

resource "aws_iam_user" "model_artifacts_reader" {
  name = "${var.project}-model-artifacts-reader"

  tags = {
    Name    = "${var.project}-model-artifacts-reader"
    Project = var.project
  }
}

resource "aws_iam_user_policy" "model_artifacts_reader" {
  name = "${var.project}-model-artifacts-reader"
  user = aws_iam_user.model_artifacts_reader.name

  policy = jsonencode({
    Version = "2012-10-17"
    Statement = [
      {
        Sid      = "ModelArtifactObjects"
        Effect   = "Allow"
        Action   = "s3:GetObject"
        Resource = "${aws_s3_bucket.media.arn}/model-artifacts/*"
      },
      {
        Sid       = "ListModelArtifacts"
        Effect    = "Allow"
        Action    = "s3:ListBucket"
        Resource  = aws_s3_bucket.media.arn
        Condition = { StringLike = { "s3:prefix" = ["model-artifacts/*"] } }
      }
    ]
  })
}
